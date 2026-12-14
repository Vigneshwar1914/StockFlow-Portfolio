Describe 'Start-StockFlow-Local-HTTPS SMTP configuration' {
    It 'passes only the loopback Mailpit SMTP settings to the protected launcher and restores the prior process environment' {
        $launcher = Join-Path $PSScriptRoot '..\Start-StockFlow-Local-HTTPS.ps1'
        $names = @('SMTP_HOST', 'SMTP_PORT', 'SMTP_AUTH', 'SMTP_TLS', 'SMTP_USERNAME', 'SMTP_PASSWORD', 'SMTP_FROM')
        $original = @{}
        foreach ($name in $names) {
            $original[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
        }
        $originalOrigin = [Environment]::GetEnvironmentVariable('STOCKFLOW_BROWSER_ALLOWED_ORIGINS', 'Process')
        $originalLocalAppData = [Environment]::GetEnvironmentVariable('LOCALAPPDATA', 'Process')
        $testRoot = Join-Path $env:TEMP ('StockFlowLauncherTest-' + [Guid]::NewGuid().ToString('N'))
        $protectedDirectory = Join-Path $testRoot 'StockFlow\runtime-m2'
        New-Item -ItemType Directory -Path $protectedDirectory -Force | Out-Null
        New-Item -ItemType File -Path (Join-Path $protectedDirectory 'Start-StockFlow-Local-HTTPS.ps1') | Out-Null

        foreach ($name in $names) {
            [Environment]::SetEnvironmentVariable($name, 'preserve-' + $name, 'Process')
        }
        [Environment]::SetEnvironmentVariable('LOCALAPPDATA', $testRoot, 'Process')

        try {
            Mock Start-Process {
                $global:stockFlowObservedSmtp = @{
                    STOCKFLOW_BROWSER_ALLOWED_ORIGINS = [Environment]::GetEnvironmentVariable('STOCKFLOW_BROWSER_ALLOWED_ORIGINS', 'Process')
                    SMTP_HOST = [Environment]::GetEnvironmentVariable('SMTP_HOST', 'Process')
                    SMTP_PORT = [Environment]::GetEnvironmentVariable('SMTP_PORT', 'Process')
                    SMTP_AUTH = [Environment]::GetEnvironmentVariable('SMTP_AUTH', 'Process')
                    SMTP_TLS = [Environment]::GetEnvironmentVariable('SMTP_TLS', 'Process')
                    SMTP_USERNAME = [Environment]::GetEnvironmentVariable('SMTP_USERNAME', 'Process')
                    SMTP_PASSWORD = [Environment]::GetEnvironmentVariable('SMTP_PASSWORD', 'Process')
                    SMTP_FROM = [Environment]::GetEnvironmentVariable('SMTP_FROM', 'Process')
                }
                [pscustomobject]@{ ExitCode = 0 }
            }

            & $launcher

            $global:stockFlowObservedSmtp.STOCKFLOW_BROWSER_ALLOWED_ORIGINS | Should Be 'https://localhost:4200'
            $global:stockFlowObservedSmtp.SMTP_HOST | Should Be '127.0.0.1'
            $global:stockFlowObservedSmtp.SMTP_PORT | Should Be '1025'
            $global:stockFlowObservedSmtp.SMTP_AUTH | Should Be 'false'
            $global:stockFlowObservedSmtp.SMTP_TLS | Should Be 'false'
            $global:stockFlowObservedSmtp.SMTP_USERNAME | Should BeNullOrEmpty
            $global:stockFlowObservedSmtp.SMTP_PASSWORD | Should BeNullOrEmpty
            $global:stockFlowObservedSmtp.SMTP_FROM | Should Be 'stockflow@localhost'
            foreach ($name in $names) {
                [Environment]::GetEnvironmentVariable($name, 'Process') | Should Be ('preserve-' + $name)
            }
            [Environment]::GetEnvironmentVariable('STOCKFLOW_BROWSER_ALLOWED_ORIGINS', 'Process') | Should Be $originalOrigin
            Assert-MockCalled Start-Process -Times 1 -Exactly
        }
        finally {
            foreach ($name in $names) {
                [Environment]::SetEnvironmentVariable($name, $original[$name], 'Process')
            }
            [Environment]::SetEnvironmentVariable('LOCALAPPDATA', $originalLocalAppData, 'Process')
            [Environment]::SetEnvironmentVariable('STOCKFLOW_BROWSER_ALLOWED_ORIGINS', $originalOrigin, 'Process')
            Remove-Variable -Name stockFlowObservedSmtp -Scope Global -ErrorAction SilentlyContinue
            Remove-Item -LiteralPath $testRoot -Recurse -Force -ErrorAction SilentlyContinue
        }
    }
}
