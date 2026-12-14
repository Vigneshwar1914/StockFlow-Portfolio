$script:provisionerPath = Join-Path $PSScriptRoot 'Provision-DemoCatalogue.ps1'
$script:tokens = $null
$script:parseErrors = $null
$script:provisionerAst = [System.Management.Automation.Language.Parser]::ParseFile(
    $script:provisionerPath, [ref]$script:tokens, [ref]$script:parseErrors)
$script:verificationGuardAst = $script:provisionerAst.FindAll({
    param($node)
    $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
        $node.Name -eq 'Test-StockFlowVerificationTarget'
}, $true) | Select-Object -First 1
$script:apiInvokerAst = $script:provisionerAst.FindAll({
    param($node)
    $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
        $node.Name -eq 'Invoke-StockFlowApi'
}, $true) | Select-Object -First 1

Describe 'StockFlow isolated verification target guard' {
    It 'accepts only a loopback API and connected stockflow_verify identity at V26' {
        $script:parseErrors.Count | Should Be 0
        $script:verificationGuardAst | Should Not Be $null
        . ([scriptblock]::Create($script:verificationGuardAst.Extent.Text))
        $proofPath = Join-Path $env:TEMP ('stockflow-verify-proof-' + [guid]::NewGuid().ToString('N') + '.json')
        try {
            $proof = [pscustomobject]@{
                host = '127.0.0.1'; port = 3306; database = 'stockflow_verify'
                username = 'stockflow_verify_runtime'; schemaVersion = 26
                superAdminId = '8132570e-00d3-43ef-92bf-1a2705cbf6e7'
            }
            [IO.File]::WriteAllText($proofPath, (ConvertTo-Json $proof -Compress), [Text.UTF8Encoding]::new($false))

            (Test-StockFlowVerificationTarget -ApiBaseUri 'http://127.0.0.1:49152' `
                -DbUrl 'jdbc:mysql://127.0.0.1:3306/stockflow_verify?useUnicode=true' `
                -DbUsername 'stockflow_verify_runtime' -IdentityPath $proofPath).superAdminId |
                Should Be '8132570e-00d3-43ef-92bf-1a2705cbf6e7'
        } finally {
            Remove-Item -LiteralPath $proofPath -Force -ErrorAction SilentlyContinue
            Remove-Item Function:\Test-StockFlowVerificationTarget -ErrorAction SilentlyContinue
        }
    }

    It 'rejects stockflow_local, stockflow_test, unknown schemas and production hosts' {
        . ([scriptblock]::Create($script:verificationGuardAst.Extent.Text))
        $proofPath = Join-Path $env:TEMP ('stockflow-verify-proof-' + [guid]::NewGuid().ToString('N') + '.json')
        $proof = [pscustomobject]@{
            host = '127.0.0.1'; port = 3306; database = 'stockflow_verify'
            username = 'stockflow_verify_runtime'; schemaVersion = 26
            superAdminId = '8132570e-00d3-43ef-92bf-1a2705cbf6e7'
        }
        [IO.File]::WriteAllText($proofPath, (ConvertTo-Json $proof -Compress), [Text.UTF8Encoding]::new($false))
        try {
            foreach ($dbUrl in @(
                'jdbc:mysql://127.0.0.1:3306/stockflow_local',
                'jdbc:mysql://127.0.0.1:3306/stockflow_test',
                'jdbc:mysql://127.0.0.1:3306/other',
                'jdbc:mysql://db.example.invalid:3306/stockflow_verify')) {
                $message = $null
                try {
                    Test-StockFlowVerificationTarget -ApiBaseUri 'http://127.0.0.1:49152' `
                        -DbUrl $dbUrl -DbUsername 'stockflow_verify_runtime' -IdentityPath $proofPath | Out-Null
                } catch { $message = $_.Exception.Message }
                $message | Should Match 'verification target'
            }
        } finally {
            Remove-Item -LiteralPath $proofPath -Force -ErrorAction SilentlyContinue
            Remove-Item Function:\Test-StockFlowVerificationTarget -ErrorAction SilentlyContinue
        }
    }

    It 'rejects a non-loopback API or an API port reserved for development services' {
        . ([scriptblock]::Create($script:verificationGuardAst.Extent.Text))
        $proofPath = Join-Path $env:TEMP ('stockflow-verify-proof-' + [guid]::NewGuid().ToString('N') + '.json')
        $proof = [pscustomobject]@{
            host = '127.0.0.1'; port = 3306; database = 'stockflow_verify'
            username = 'stockflow_verify_runtime'; schemaVersion = 26
            superAdminId = '8132570e-00d3-43ef-92bf-1a2705cbf6e7'
        }
        [IO.File]::WriteAllText($proofPath, (ConvertTo-Json $proof -Compress), [Text.UTF8Encoding]::new($false))
        try {
            foreach ($apiUri in @('http://192.168.1.10:49152', 'http://127.0.0.1:8443', 'https://127.0.0.1:49152')) {
                $message = $null
                try {
                    Test-StockFlowVerificationTarget -ApiBaseUri $apiUri `
                        -DbUrl 'jdbc:mysql://127.0.0.1:3306/stockflow_verify' `
                        -DbUsername 'stockflow_verify_runtime' -IdentityPath $proofPath | Out-Null
                } catch { $message = $_.Exception.Message }
                $message | Should Match 'verification API'
            }
        } finally {
            Remove-Item -LiteralPath $proofPath -Force -ErrorAction SilentlyContinue
            Remove-Item Function:\Test-StockFlowVerificationTarget -ErrorAction SilentlyContinue
        }
    }

    It 'sends the loopback verification CSRF cookie through the same web session' {
        $script:parseErrors.Count | Should Be 0
        $script:apiInvokerAst | Should Not Be $null
        $script:apiInvokerAst.Extent.Text | Should Match '\$script:stockFlowWebSession\.Cookies\.Add\(\[uri\]'
        $script:apiInvokerAst.Extent.Text | Should Match '\$csrfCookie\.Secure = \$false'
        $script:apiInvokerAst.Extent.Text | Should Not Match '\$requestHeaders\.Cookie'
    }
}
