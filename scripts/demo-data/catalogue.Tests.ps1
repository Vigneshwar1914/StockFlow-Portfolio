Describe 'StockFlow demonstration catalogue manifest' {
    BeforeAll {
        $script:manifest = Get-Content -Raw (Join-Path $PSScriptRoot 'catalogue.json') | ConvertFrom-Json
    }

    It 'uses the fictional Indian distribution business context' {
        $script:manifest.organization | Should Be 'StockFlow Electronics Distribution'
        $script:manifest.currency | Should Be 'INR'
        $script:manifest.timeZone | Should Be 'Asia/Kolkata'
    }

    It 'contains eight categories and forty uniquely identified products' {
        $script:manifest.categories.Count | Should Be 8
        $script:manifest.products.Count | Should Be 40
        @($script:manifest.categories.code | Sort-Object -Unique).Count | Should Be 8
        @($script:manifest.products.sku | Sort-Object -Unique).Count | Should Be 40
    }

    It 'assigns each product to a declared category and reserves the demonstration SKU namespace' {
        $codes = @($script:manifest.categories.code)
        foreach ($product in $script:manifest.products) {
            $product.sku | Should Match '^DEMO-[A-Z]{3}-[0-9]{3}$'
            (@($codes) -contains $product.category) | Should Be $true
        }
    }

    It 'contains no employee credentials or contact secrets' {
        $json = $script:manifest | ConvertTo-Json -Depth 20
        $json | Should Not Match '(?i)password|secret|token|gstin|bank.?account'
    }

    It 'covers all six approved roles with synthetic email domains' {
        $roles = @($script:manifest.employees.role | Sort-Object -Unique)
        $roles.Count | Should Be 6
        foreach ($employee in $script:manifest.employees) {
            $employee.email | Should Match '@demo\.example\.invalid$'
        }
    }

    It 'contains three warehouses, suppliers, customers, and commercially priced offers' {
        $script:manifest.warehouses.Count | Should Be 3
        $script:manifest.suppliers.Count | Should Be 3
        $script:manifest.customers.Count | Should Be 4
        $script:manifest.offers.Count | Should BeGreaterThan 0
        foreach ($offer in $script:manifest.offers) {
            ([decimal] $offer.price) | Should BeGreaterThan 0
        }
    }

    It 'keeps apply execution behind an explicit local target, backup, and confirmation gate' {
        $scriptPath = Join-Path $PSScriptRoot 'Provision-DemoCatalogue.ps1'
        $source = Get-Content -Raw $scriptPath
        $source | Should Match 'TargetBackupPath'
        $source | Should Match 'stockflow_local'
        $source | Should Match 'POPULATE STOCKFLOW LOCAL DEMO DATA'
        $source | Should Match '127\\.0\\.0\\.1:3306/stockflow_local'
        $source | Should Match 'WhatIfPreference'
    }
}

Describe 'StockFlow demonstration pagination URLs' {
    It 'constructs each paginated URL under StrictMode using the production function' {
        $scriptPath = Join-Path $PSScriptRoot 'Provision-DemoCatalogue.ps1'
        $tokens = $null
        $parseErrors = $null
        $ast = [System.Management.Automation.Language.Parser]::ParseFile($scriptPath, [ref]$tokens, [ref]$parseErrors)
        $parseErrors.Count | Should Be 0
        $pageFunctionAst = $ast.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
                $node.Name -eq 'Get-StockFlowPageItems'
        }, $true) | Select-Object -First 1
        $pageFunctionAst | Should Not Be $null
        $pageFunction = [scriptblock]::Create($pageFunctionAst.Extent.Text)

        Set-StrictMode -Version Latest
        $script:pageApiPaths = [System.Collections.Generic.List[string]]::new()
        $script:pageResponseNumber = 0
        function Invoke-StockFlowApi {
            param([string] $Method, [string] $Path, [object] $Body)
            $script:pageApiPaths.Add($Path)
            $script:pageResponseNumber++
            [pscustomobject]@{
                items = @([pscustomobject]@{ page = $script:pageResponseNumber })
                total = 2
            }
        }

        . $pageFunction
        $items = @(Get-StockFlowPageItems '/api/products' 'items' 'total')

        $script:pageApiPaths.Count | Should Be 2
        $script:pageApiPaths[0] | Should Be '/api/products?page=0&size=100'
        $script:pageApiPaths[1] | Should Be '/api/products?page=1&size=100'
        $items.Count | Should Be 2

        Remove-Item Function:\Invoke-StockFlowApi -ErrorAction SilentlyContinue
        Remove-Item Function:\Get-StockFlowPageItems -ErrorAction SilentlyContinue
        Remove-Variable pageApiPaths, pageResponseNumber -Scope Script -ErrorAction SilentlyContinue
    }
}

Describe 'StockFlow supported password sign-in' {
    It 'uses the supported login API with CSRF and the same loopback session' {
        $scriptPath = Join-Path $PSScriptRoot 'Provision-DemoCatalogue.ps1'
        $tokens = $null
        $parseErrors = $null
        $ast = [System.Management.Automation.Language.Parser]::ParseFile($scriptPath, [ref]$tokens, [ref]$parseErrors)
        $loginFunctionAst = $ast.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
                $node.Name -eq 'Get-StockFlowAccessTokenFromPassword'
        }, $true) | Select-Object -First 1
        $loginFunctionAst | Should Not Be $null

        $script:VerificationOnly = $true
        $script:capturedLoginRequests = [System.Collections.Generic.List[object]]::new()
        function Invoke-RestMethod {
            param($Method, $Uri, $Headers, $ErrorAction, $WebSession, $ContentType, $Body)
            $script:capturedLoginRequests.Add([pscustomobject]@{
                Method = $Method; Uri = $Uri; Headers = $Headers; WebSession = $WebSession
                ContentType = $ContentType; Body = $Body
            })
            if ($Uri -like '*/api/auth/csrf') {
                return [pscustomobject]@{ headerName = 'X-XSRF-TOKEN'; token = 'csrf-login-sentinel' }
            }
            return [pscustomobject]@{ accessToken = 'supported-login-token-sentinel' }
        }
        . ([scriptblock]::Create($loginFunctionAst.Extent.Text))
        $securePassword = ConvertTo-SecureString 'test-only-password' -AsPlainText -Force
        try {
            $token = Get-StockFlowAccessTokenFromPassword -ApiBaseUri 'http://127.0.0.1:49152' `
                -Email 'employee@example.invalid' -Password $securePassword -RoleLabel 'Inventory Manager' -VerificationOnly

            $token | Should Be 'supported-login-token-sentinel'
            $script:capturedLoginRequests.Count | Should Be 2
            $script:capturedLoginRequests[0].Method | Should Be 'GET'
            ([uri] $script:capturedLoginRequests[0].Uri).AbsolutePath | Should Be '/api/auth/csrf'
            $script:capturedLoginRequests[1].Method | Should Be 'POST'
            ([uri] $script:capturedLoginRequests[1].Uri).AbsolutePath | Should Be '/api/auth/login'
            $script:capturedLoginRequests[0].WebSession | Should Be $script:capturedLoginRequests[1].WebSession
            $script:capturedLoginRequests[1].Headers['API-Version'] | Should Be '1.0'
            $script:capturedLoginRequests[1].Headers['X-XSRF-TOKEN'] | Should Be 'csrf-login-sentinel'
            $script:capturedLoginRequests[1].Headers.ContainsKey('Authorization') | Should Be $false
            $script:capturedLoginRequests[1].ContentType | Should Be 'application/json'
            $loginBody = $script:capturedLoginRequests[1].Body | ConvertFrom-Json
            $loginBody.email | Should Be 'employee@example.invalid'
            $loginBody.password | Should Be 'test-only-password'
            $cookies = $script:capturedLoginRequests[1].WebSession.Cookies.GetCookies([uri] 'http://127.0.0.1:49152/')
            $cookies['XSRF-TOKEN'].Value | Should Be 'csrf-login-sentinel'
        } finally {
            $securePassword.Dispose()
            Remove-Item Function:\Invoke-RestMethod -ErrorAction SilentlyContinue
            Remove-Item Function:\Get-StockFlowAccessTokenFromPassword -ErrorAction SilentlyContinue
            Remove-Variable VerificationOnly, capturedLoginRequests -Scope Script -ErrorAction SilentlyContinue
        }
    }
}

Describe 'StockFlow demonstration API error reporting' {
    It 'performs the employee CSRF exchange and reuses its cookie session for a mutation' {
        $scriptPath = Join-Path $PSScriptRoot 'Provision-DemoCatalogue.ps1'
        $tokens = $null
        $parseErrors = $null
        $ast = [System.Management.Automation.Language.Parser]::ParseFile($scriptPath, [ref]$tokens, [ref]$parseErrors)
        $apiFunctionAst = $ast.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
                $node.Name -eq 'Invoke-StockFlowApi'
        }, $true) | Select-Object -First 1
        $apiFunctionAst | Should Not Be $null

        Set-StrictMode -Version Latest
        $script:root = 'https://localhost:8443'
        $script:VerificationOnly = $false
        $script:token = 'admin-token-sentinel'
        $script:provisioningStage = 'synthetic employee and role provisioning'
        $script:stockFlowWebSession = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
        $script:tokenRoleByValue = @{ 'admin-token-sentinel' = 'superAdmin' }
        $script:currentProvisioningTokens = @{ superAdmin = 'admin-token-sentinel' }
        $script:lastSuperAdminReauthentication = [DateTime]::MinValue
        $script:capturedRequests = [System.Collections.Generic.List[object]]::new()
        function Invoke-RestMethod {
            param($Method, $Uri, $Headers, $ErrorAction, $WebSession, $ContentType, $Body)
            $script:capturedRequests.Add([pscustomobject]@{
                Method = $Method; Uri = $Uri; Headers = $Headers; WebSession = $WebSession
            })
            if ($Uri -like '*/api/auth/csrf') {
                return [pscustomobject]@{ headerName = 'X-XSRF-TOKEN'; token = 'csrf-token-sentinel' }
            }
            return [pscustomobject]@{ accepted = $true }
        }

        . ([scriptblock]::Create($apiFunctionAst.Extent.Text))
        $response = Invoke-StockFlowApi POST '/api/employees' @{ employeeCode = 'DEMO-TEST' }

        $script:capturedRequests.Count | Should Be 2
        $script:capturedRequests[0].Method | Should Be 'GET'
        ([uri] $script:capturedRequests[0].Uri).AbsolutePath | Should Be '/api/auth/csrf'
        $script:capturedRequests[1].Method | Should Be 'POST'
        ([uri] $script:capturedRequests[1].Uri).AbsolutePath | Should Be '/api/employees'
        $script:capturedRequests[0].WebSession | Should Be $script:capturedRequests[1].WebSession
        $script:capturedRequests[1].Headers.Authorization | Should Be 'Bearer admin-token-sentinel'
        $script:capturedRequests[1].Headers['X-XSRF-TOKEN'] | Should Be 'csrf-token-sentinel'
        $script:capturedRequests[1].Headers['API-Version'] | Should Be '1.0'
        $response.accepted | Should Be $true

        Remove-Item Function:\Invoke-RestMethod -ErrorAction SilentlyContinue
        Remove-Item Function:\Invoke-StockFlowApi -ErrorAction SilentlyContinue
        Remove-Variable root, VerificationOnly, token, provisioningStage, stockFlowWebSession, tokenRoleByValue, currentProvisioningTokens, lastSuperAdminReauthentication, capturedRequests -Scope Script -ErrorAction SilentlyContinue
    }

    It 'does not request organization-wide grants for roles excluded by the API contract' {
        $scriptPath = Join-Path $PSScriptRoot 'Provision-DemoCatalogue.ps1'
        $tokens = $null
        $parseErrors = $null
        $ast = [System.Management.Automation.Language.Parser]::ParseFile($scriptPath, [ref]$tokens, [ref]$parseErrors)
        $eligibleFunctionAst = $ast.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
                $node.Name -eq 'Test-StockFlowGlobalGrantEligible'
        }, $true) | Select-Object -First 1
        $eligibleFunctionAst | Should Not Be $null
        $eligibleFunction = [scriptblock]::Create($eligibleFunctionAst.Extent.Text)
        . $eligibleFunction

        (Test-StockFlowGlobalGrantEligible 'SUPER_ADMIN') | Should Be $false
        (Test-StockFlowGlobalGrantEligible 'WAREHOUSE_STAFF') | Should Be $false
        (Test-StockFlowGlobalGrantEligible 'PROCUREMENT_MANAGER') | Should Be $true

        Remove-Item Function:\Test-StockFlowGlobalGrantEligible -ErrorAction SilentlyContinue
    }

    It 'reads optional employee scope fields safely under StrictMode' {
        $scriptPath = Join-Path $PSScriptRoot 'Provision-DemoCatalogue.ps1'
        $tokens = $null
        $parseErrors = $null
        $ast = [System.Management.Automation.Language.Parser]::ParseFile($scriptPath, [ref]$tokens, [ref]$parseErrors)
        $scopeFunctionAst = $ast.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
                $node.Name -eq 'Get-StockFlowEmployeeProvisioningScope'
        }, $true) | Select-Object -First 1
        $scopeFunctionAst | Should Not Be $null
        . ([scriptblock]::Create($scopeFunctionAst.Extent.Text))
        Set-StrictMode -Version Latest

        $manifest = Get-Content -Raw (Join-Path $PSScriptRoot 'catalogue.json') | ConvertFrom-Json
        $globalAdmin = Get-StockFlowEmployeeProvisioningScope $manifest.employees[0]
        $warehouseStaff = Get-StockFlowEmployeeProvisioningScope $manifest.employees[3]

        $globalAdmin.Global | Should Be $true
        $globalAdmin.Warehouses.Count | Should Be 0
        $warehouseStaff.Global | Should Be $false
        $warehouseStaff.Warehouses.Count | Should Be 1

        Remove-Item Function:\Get-StockFlowEmployeeProvisioningScope -ErrorAction SilentlyContinue
    }

    It 'completes recent Super Admin reauthentication before approval actions' {
        $scriptPath = Join-Path $PSScriptRoot 'Provision-DemoCatalogue.ps1'
        $tokens = $null
        $parseErrors = $null
        $ast = [System.Management.Automation.Language.Parser]::ParseFile($scriptPath, [ref]$tokens, [ref]$parseErrors)
        $apiFunctionAst = $ast.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
                $node.Name -eq 'Invoke-StockFlowApi'
        }, $true) | Select-Object -First 1
        $reauthFunctionAst = $ast.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
                $node.Name -eq 'Ensure-StockFlowRecentSuperAdminAuthentication'
        }, $true) | Select-Object -First 1
        $apiFunctionAst | Should Not Be $null
        $reauthFunctionAst | Should Not Be $null

        Set-StrictMode -Version Latest
        $script:root = 'https://localhost:8443'
        $script:VerificationOnly = $false
        $script:token = 'admin-token-sentinel'
        $script:stockFlowWebSession = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
        $script:tokenRoleByValue = @{ 'admin-token-sentinel' = 'superAdmin' }
        $script:currentProvisioningTokens = @{ superAdmin = 'admin-token-sentinel' }
        $script:lastSuperAdminReauthentication = [DateTime]::MinValue
        $script:capturedRequests = [System.Collections.Generic.List[object]]::new()
        function Read-Host { param($Prompt, [switch] $AsSecureString) ConvertTo-SecureString 'test-only-password' -AsPlainText -Force }
        function Invoke-RestMethod {
            param($Method, $Uri, $Headers, $ErrorAction, $WebSession, $ContentType, $Body)
            $script:capturedRequests.Add([pscustomobject]@{
                Method = $Method; Path = ([uri] $Uri).AbsolutePath; Headers = $Headers; Body = $Body; WebSession = $WebSession
            })
            if ($Uri -like '*/api/auth/csrf') { return [pscustomobject]@{ headerName = 'X-XSRF-TOKEN'; token = 'csrf-token-sentinel' } }
            if ($Uri -like '*/api/purchase-orders/*/decision') { return [pscustomobject]@{ status = 'APPROVED' } }
            return $null
        }

        . ([scriptblock]::Create($reauthFunctionAst.Extent.Text))
        . ([scriptblock]::Create($apiFunctionAst.Extent.Text))
        $result = Invoke-StockFlowApi POST '/api/purchase-orders/example/decision' @{ expectedVersion = 1 }

        $script:capturedRequests.Count | Should Be 3
        $script:capturedRequests[0].Path | Should Be '/api/auth/csrf'
        $script:capturedRequests[1].Path | Should Be '/api/auth/reauthenticate'
        $script:capturedRequests[1].Headers['X-XSRF-TOKEN'] | Should Be 'csrf-token-sentinel'
        $script:capturedRequests[2].Path | Should Be '/api/purchase-orders/example/decision'
        $script:lastSuperAdminReauthentication | Should BeGreaterThan ([DateTime]::MinValue)
        $result.status | Should Be 'APPROVED'

        Remove-Item Function:\Read-Host -ErrorAction SilentlyContinue
        Remove-Item Function:\Invoke-RestMethod -ErrorAction SilentlyContinue
        Remove-Item Function:\Invoke-StockFlowApi -ErrorAction SilentlyContinue
        Remove-Item Function:\Ensure-StockFlowRecentSuperAdminAuthentication -ErrorAction SilentlyContinue
        Remove-Variable root, VerificationOnly, token, stockFlowWebSession, tokenRoleByValue, currentProvisioningTokens, lastSuperAdminReauthentication, capturedRequests -Scope Script -ErrorAction SilentlyContinue
    }

    It 'renews an expired registered access token through concealed supported sign-in' {
        $scriptPath = Join-Path $PSScriptRoot 'Provision-DemoCatalogue.ps1'
        $tokens = $null
        $parseErrors = $null
        $ast = [System.Management.Automation.Language.Parser]::ParseFile($scriptPath, [ref]$tokens, [ref]$parseErrors)
        $apiFunctionAst = $ast.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
                $node.Name -eq 'Invoke-StockFlowApi'
        }, $true) | Select-Object -First 1
        $apiFunctionAst | Should Not Be $null
        $loginFunctionAst = $ast.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
                $node.Name -eq 'Get-StockFlowAccessTokenFromPassword'
        }, $true) | Select-Object -First 1
        $loginFunctionAst | Should Not Be $null

        Set-StrictMode -Version Latest
        $script:root = 'https://localhost:8443'
        $script:ApiBaseUri = [uri] 'https://localhost:8443'
        $script:VerificationOnly = $false
        $script:token = 'old-token-sentinel'
        $script:stockFlowWebSession = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
        $script:tokenRoleByValue = @{ 'old-token-sentinel' = 'procurementManager' }
        $script:currentProvisioningTokens = @{ procurementManager = 'old-token-sentinel' }
        $script:roleLoginEmails = @{ procurementManager = 'procurement@example.invalid' }
        $script:lastSuperAdminReauthentication = [DateTime]::MinValue
        $script:capturedAuthorization = [System.Collections.Generic.List[string]]::new()
        function Read-Host { param($Prompt, [switch] $AsSecureString) ConvertTo-SecureString 'test-only-password' -AsPlainText -Force }
        function Invoke-RestMethod {
            param($Method, $Uri, $Headers, $ErrorAction, $WebSession, $ContentType, $Body)
            if ($Uri -like '*/api/auth/csrf') {
                return [pscustomobject]@{ headerName = 'X-XSRF-TOKEN'; token = 'csrf-refresh-sentinel' }
            }
            if ($Uri -like '*/api/auth/login') { return [pscustomobject]@{ accessToken = 'new-token-sentinel' } }
            $script:capturedAuthorization.Add($Headers.Authorization)
            if ($script:capturedAuthorization.Count -eq 1) { throw 'The remote server returned an error: (401) Unauthorized.' }
            return [pscustomobject]@{ accepted = $true }
        }

        . ([scriptblock]::Create($loginFunctionAst.Extent.Text))
        . ([scriptblock]::Create($apiFunctionAst.Extent.Text))
        $result = Invoke-StockFlowApi GET '/api/suppliers?page=0' $null 'old-token-sentinel'

        $script:capturedAuthorization.Count | Should Be 2
        $script:capturedAuthorization[0] | Should Be 'Bearer old-token-sentinel'
        $script:capturedAuthorization[1] | Should Be 'Bearer new-token-sentinel'
        $result.accepted | Should Be $true

        Remove-Item Function:\Read-Host -ErrorAction SilentlyContinue
        Remove-Item Function:\Invoke-RestMethod -ErrorAction SilentlyContinue
        Remove-Item Function:\Get-StockFlowAccessTokenFromPassword -ErrorAction SilentlyContinue
        Remove-Item Function:\Invoke-StockFlowApi -ErrorAction SilentlyContinue
        Remove-Variable root, ApiBaseUri, VerificationOnly, token, stockFlowWebSession, tokenRoleByValue, currentProvisioningTokens, roleLoginEmails, lastSuperAdminReauthentication, capturedAuthorization -Scope Script -ErrorAction SilentlyContinue
    }

    It 'does not mistake a failed reauthentication password proof for an expired access token' {
        $scriptPath = Join-Path $PSScriptRoot 'Provision-DemoCatalogue.ps1'
        $tokens = $null
        $parseErrors = $null
        $ast = [System.Management.Automation.Language.Parser]::ParseFile($scriptPath, [ref]$tokens, [ref]$parseErrors)
        $apiFunctionAst = $ast.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
                $node.Name -eq 'Invoke-StockFlowApi'
        }, $true) | Select-Object -First 1
        $apiFunctionAst | Should Not Be $null

        Set-StrictMode -Version Latest
        $script:root = 'https://localhost:8443'
        $script:VerificationOnly = $false
        $script:token = 'admin-token-sentinel'
        $script:provisioningStage = 'authentication revalidation'
        $script:stockFlowWebSession = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
        $script:tokenRoleByValue = @{ 'admin-token-sentinel' = 'superAdmin' }
        $script:currentProvisioningTokens = @{ superAdmin = 'admin-token-sentinel' }
        $script:lastSuperAdminReauthentication = [DateTime]::MinValue
        function Read-Host { throw 'Unexpected access-token prompt.' }
        function Invoke-RestMethod {
            param($Method, $Uri, $Headers, $ErrorAction, $WebSession, $ContentType, $Body)
            if ($Uri -like '*/api/auth/csrf') { return [pscustomobject]@{ headerName = 'X-XSRF-TOKEN'; token = 'csrf-token-sentinel' } }
            throw 'The remote server returned an error: (401) Unauthorized.'
        }

        . ([scriptblock]::Create($apiFunctionAst.Extent.Text))
        $message = $null
        try {
            Invoke-StockFlowApi POST '/api/auth/reauthenticate' @{ currentPassword = 'test-only-password' } | Out-Null
        } catch {
            $message = $_.Exception.Message
        }

        $message | Should Match 'POST /api/auth/reauthenticate'
        $message | Should Match 'HTTP 401 Unauthorized'
        $message | Should Not Match 'Unexpected access-token prompt'

        Remove-Item Function:\Read-Host -ErrorAction SilentlyContinue
        Remove-Item Function:\Invoke-RestMethod -ErrorAction SilentlyContinue
        Remove-Item Function:\Invoke-StockFlowApi -ErrorAction SilentlyContinue
        Remove-Variable root, VerificationOnly, token, provisioningStage, stockFlowWebSession, tokenRoleByValue, currentProvisioningTokens, lastSuperAdminReauthentication -Scope Script -ErrorAction SilentlyContinue
    }

    It 'retains the administrator bearer token as a string for later approval requests' {
        $scriptPath = Join-Path $PSScriptRoot 'Provision-DemoCatalogue.ps1'
        $tokens = $null
        $parseErrors = $null
        $ast = [System.Management.Automation.Language.Parser]::ParseFile($scriptPath, [ref]$tokens, [ref]$parseErrors)
        $assignment = $ast.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.AssignmentStatementAst] -and
                $node.Left -is [System.Management.Automation.Language.VariableExpressionAst] -and
                $node.Left.VariablePath.UserPath -eq 'adminForApproval'
        }, $true) | Select-Object -First 1
        $assignment | Should Not Be $null
        $apiFunctionAst = $ast.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
                $node.Name -eq 'Invoke-StockFlowApi'
        }, $true) | Select-Object -First 1
        $apiFunctionAst | Should Not Be $null
        $reauthFunctionAst = $ast.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
                $node.Name -eq 'Ensure-StockFlowRecentSuperAdminAuthentication'
        }, $true) | Select-Object -First 1
        $reauthFunctionAst | Should Not Be $null

        $script:token = 'admin-token-sentinel'
        $script:root = 'https://localhost:8443'
        $script:stockFlowWebSession = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
        $script:tokenRoleByValue = @{ 'admin-token-sentinel' = 'superAdmin' }
        $script:currentProvisioningTokens = @{ superAdmin = 'admin-token-sentinel' }
        $script:lastSuperAdminReauthentication = [DateTime]::UtcNow
        $script:capturedAuthorization = $null
        function Invoke-RestMethod {
            param($Method, $Uri, $Headers, $ErrorAction, $WebSession, $ContentType, $Body)
            $script:capturedAuthorization = $Headers.Authorization
            [pscustomobject]@{ accepted = $true }
        }

        . ([scriptblock]::Create($reauthFunctionAst.Extent.Text))
        . ([scriptblock]::Create($apiFunctionAst.Extent.Text))
        . ([scriptblock]::Create($assignment.Extent.Text))
        Invoke-StockFlowApi POST '/api/purchase-orders/example/decision' $null $adminForApproval

        $adminForApproval.GetType().FullName | Should Be 'System.String'
        $adminForApproval | Should Be 'admin-token-sentinel'
        $script:capturedAuthorization | Should Be 'Bearer admin-token-sentinel'

        Remove-Item Function:\Invoke-RestMethod -ErrorAction SilentlyContinue
        Remove-Item Function:\Invoke-StockFlowApi -ErrorAction SilentlyContinue
        Remove-Variable token, root, stockFlowWebSession, tokenRoleByValue, currentProvisioningTokens, lastSuperAdminReauthentication, capturedAuthorization, adminForApproval -Scope Script -ErrorAction SilentlyContinue
    }

    It 'reports method endpoint stage and status without exposing the bearer token' {
        $scriptPath = Join-Path $PSScriptRoot 'Provision-DemoCatalogue.ps1'
        $tokens = $null
        $parseErrors = $null
        $ast = [System.Management.Automation.Language.Parser]::ParseFile($scriptPath, [ref]$tokens, [ref]$parseErrors)
        $apiFunctionAst = $ast.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
                $node.Name -eq 'Invoke-StockFlowApi'
        }, $true) | Select-Object -First 1
        $apiFunctionAst | Should Not Be $null
        $apiFunction = [scriptblock]::Create($apiFunctionAst.Extent.Text)

        Set-StrictMode -Version Latest
        $script:root = 'https://localhost:8443'
        $script:provisioningStage = 'catalogue discovery'
        $script:token = 'sensitive-bearer-token-sentinel'
        $script:stockFlowWebSession = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
        $script:tokenRoleByValue = @{}
        $script:currentProvisioningTokens = @{}
        $script:lastSuperAdminReauthentication = [DateTime]::MinValue
        function Invoke-RestMethod {
            param($Method, $Uri, $Headers, $ErrorAction, $WebSession, $ContentType, $Body)
            throw 'The remote server returned an error: (401) Unauthorized. Bearer sensitive-bearer-token-sentinel'
        }

        . $apiFunction
        $message = $null
        try {
            Invoke-StockFlowApi GET '/api/categories?page=0&size=100' $null
        } catch {
            $message = $_.Exception.Message
        }

        $message | Should Match 'GET /api/categories'
        $message | Should Match 'catalogue discovery'
        $message | Should Match 'HTTP 401 Unauthorized'
        $message | Should Not Match 'sensitive-bearer-token-sentinel'
        $message | Should Not Match 'page=0'

        Remove-Item Function:\Invoke-RestMethod -ErrorAction SilentlyContinue
        Remove-Item Function:\Invoke-StockFlowApi -ErrorAction SilentlyContinue
        Remove-Variable root, provisioningStage, token, stockFlowWebSession, tokenRoleByValue, currentProvisioningTokens, lastSuperAdminReauthentication -Scope Script -ErrorAction SilentlyContinue
    }
}

Describe 'StockFlow employee activation sequencing' {
    It 'issues the activation code only after the employee access assignments are complete' {
        $scriptPath = Join-Path $PSScriptRoot 'Provision-DemoCatalogue.ps1'
        $source = Get-Content -Raw $scriptPath
        $loopStart = $source.IndexOf('$activationPending = $false', [StringComparison]::Ordinal)
        $loopEnd = $source.IndexOf("if (`$Apply -and `$activationPending)", $loopStart, [StringComparison]::Ordinal)
        $employeeLoop = $source.Substring($loopStart, $loopEnd - $loopStart)
        $warehouseAssignment = $employeeLoop.IndexOf('/warehouse-assignments', [StringComparison]::Ordinal)
        $roleAssignment = $employeeLoop.IndexOf('/role-assignments', [StringComparison]::Ordinal)
        $activationRequest = $employeeLoop.IndexOf('/activation-requests', [StringComparison]::Ordinal)

        $warehouseAssignment | Should BeGreaterThan -1
        $roleAssignment | Should BeGreaterThan -1
        $activationRequest | Should BeGreaterThan $warehouseAssignment
        $activationRequest | Should BeGreaterThan $roleAssignment
    }
}
