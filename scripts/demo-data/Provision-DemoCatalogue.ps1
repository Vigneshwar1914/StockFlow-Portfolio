[CmdletBinding(SupportsShouldProcess = $true)]
param(
    [Parameter(Mandatory = $true)]
    [uri] $ApiBaseUri,
    [switch] $Apply,
    [string] $TargetBackupPath,
    [switch] $VerificationOnly,
    [string] $VerificationIdentityPath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Get-StockFlowAcceptedReceiptQuantity {
    [CmdletBinding()]
    param([AllowNull()][object[]] $Receipts)

    [decimal] $total = 0
    foreach ($receipt in $Receipts) {
        if ($null -eq $receipt) { continue }
        $linesProperty = $receipt.PSObject.Properties['lines']
        if ($null -eq $linesProperty) { continue }
        foreach ($line in @($linesProperty.Value)) {
            if ($null -eq $line) { continue }
            $quantityProperty = $line.PSObject.Properties['acceptedQuantity']
            if ($null -eq $quantityProperty -or $null -eq $quantityProperty.Value) { continue }
            $total += [decimal]::Parse([string] $quantityProperty.Value,
                [Globalization.CultureInfo]::InvariantCulture)
        }
    }
    return $total
}

function Get-StockFlowOpeningStockAction {
    [CmdletBinding()]
    param(
        [AllowNull()][object[]] $Entries,
        [Parameter(Mandatory = $true)][string] $MappingId,
        [Parameter(Mandatory = $true)][string] $WarehouseId,
        [Parameter(Mandatory = $true)][decimal] $TargetQuantity,
        [Parameter(Mandatory = $true)][decimal] $ExistingPhysical
    )

    $matching = @($Entries | Where-Object { [string] $_.mappingId -ceq $MappingId })
    if ($matching.Count -eq 0) {
        if ($ExistingPhysical -gt 0) {
            throw 'Existing physical stock has no matching opening-stock entry; no duplicate opening stock was attempted.'
        }
        return 'CREATE'
    }

    $expected = @($matching | Where-Object {
        [string] $_.warehouseId -ceq $WarehouseId -and
        [string] $_.reason -ceq 'Post synthetic demonstration opening inventory.' -and
        $_.status -in @('PENDING', 'APPROVED') -and
        [decimal] $_.quantity -eq $TargetQuantity
    }) | Select-Object -First 1
    if ($null -eq $expected) {
        throw 'Existing opening-stock entry conflicts with the demonstration quantity or marker; no override was attempted.'
    }
    return 'RESUME'
}

function Get-StockFlowDemoSalesOrder {
    [CmdletBinding()]
    param(
        [AllowNull()][object[]] $Orders,
        [AllowNull()][object[]] $AuditEvents,
        [Parameter(Mandatory = $true)][string] $Reason,
        [Parameter(Mandatory = $true)][string] $CustomerId,
        [Parameter(Mandatory = $true)][string] $WarehouseId,
        [Parameter(Mandatory = $true)][string] $ProductId,
        [Parameter(Mandatory = $true)][decimal] $Quantity
    )

    $events = @($AuditEvents | Where-Object {
        $_.resourceType -ceq 'SALES_ORDER' -and $_.action -ceq 'SALES_ORDER_CREATED' -and
        $_.reason -ceq $Reason -and $null -ne $_.resourceId
    })
    if ($events.Count -gt 1) {
        throw 'Multiple sales-order audit markers match the demonstration request; no order was selected.'
    }
    if ($events.Count -eq 0) { return $null }

    $matches = @($Orders | Where-Object { [string] $_.id -ceq [string] $events[0].resourceId })
    if ($matches.Count -ne 1) {
        throw 'The sales-order audit marker does not resolve to exactly one visible order; no duplicate was created.'
    }
    $order = $matches[0]
    if ([string] $order.customerId -cne $CustomerId -or [string] $order.warehouseId -cne $WarehouseId -or
        @($order.lines).Count -ne 1 -or [string] $order.lines[0].productId -cne $ProductId -or
        [decimal] $order.lines[0].quantity -ne $Quantity) {
        throw 'The sales order identified by the demonstration audit marker conflicts with the demonstration request; no override was attempted.'
    }
    return $order
}

function Test-StockFlowVerificationTarget {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][uri] $ApiBaseUri,
        [Parameter(Mandatory = $true)][string] $DbUrl,
        [Parameter(Mandatory = $true)][string] $DbUsername,
        [Parameter(Mandatory = $true)][string] $IdentityPath
    )

    $reservedApiPorts = @(1025, 3306, 4200, 8025, 8443)
    if (-not $ApiBaseUri.IsAbsoluteUri -or $ApiBaseUri.Scheme -cne 'http' -or
        $ApiBaseUri.Host -cne '127.0.0.1' -or $ApiBaseUri.Port -lt 1024 -or
        $ApiBaseUri.Port -in $reservedApiPorts -or $ApiBaseUri.AbsolutePath -cne '/' -or
        $ApiBaseUri.UserInfo -or $ApiBaseUri.Query -or $ApiBaseUri.Fragment) {
        throw 'The verification API must be an isolated HTTP runtime on a separate 127.0.0.1 port.'
    }
    if ($DbUrl -notmatch '^jdbc:mysql://127\.0\.0\.1:3306/stockflow_verify(?:\?.*)?$' -or
        $DbUsername -cne 'stockflow_verify_runtime') {
        throw 'The verification target must use stockflow_verify on native loopback MySQL as stockflow_verify_runtime.'
    }
    if (-not (Test-Path -LiteralPath $IdentityPath -PathType Leaf)) {
        throw 'The connected verification database identity proof is missing.'
    }

    try {
        $identity = Get-Content -Raw -LiteralPath $IdentityPath | ConvertFrom-Json -ErrorAction Stop
        $adminId = [guid]::Parse([string] $identity.superAdminId)
    } catch {
        throw 'The connected verification database identity proof is invalid.'
    }
    if ([string] $identity.host -cne '127.0.0.1' -or [int] $identity.port -ne 3306 -or
        [string] $identity.database -cne 'stockflow_verify' -or
        [string] $identity.username -cne 'stockflow_verify_runtime' -or
        [int] $identity.schemaVersion -ne 26) {
        throw 'The connected database identity is not the approved stockflow_verify V26 runtime.'
    }

    return [pscustomobject]@{ SuperAdminId = $adminId.ToString() }
}

function Get-StockFlowAccessTokenFromPassword {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][uri] $ApiBaseUri,
        [Parameter(Mandatory = $true)][string] $Email,
        [Parameter(Mandatory = $true)][securestring] $Password,
        [Parameter(Mandatory = $true)][string] $RoleLabel,
        [switch] $VerificationOnly
    )

    if ([string]::IsNullOrWhiteSpace($Email) -or $Password.Length -eq 0) {
        throw "A current $RoleLabel email and password are required for supported sign-in."
    }

    $passwordPointer = [IntPtr]::Zero
    $plainPassword = $null
    $requestBody = $null
    $loginResponse = $null
    $session = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
    $root = $ApiBaseUri.AbsoluteUri.TrimEnd('/')
    try {
        $headers = @{ 'API-Version' = '1.0' }
        $csrf = Invoke-RestMethod -Method GET -Uri "$root/api/auth/csrf" -Headers $headers `
            -WebSession $session -ErrorAction Stop
        if ([string]::IsNullOrWhiteSpace([string] $csrf.headerName) -or
            [string]::IsNullOrWhiteSpace([string] $csrf.token)) {
            throw 'The CSRF endpoint returned no usable request token.'
        }
        $headers[[string] $csrf.headerName] = [string] $csrf.token
        if ($VerificationOnly) {
            $csrfCookie = [System.Net.Cookie]::new('XSRF-TOKEN', [string] $csrf.token, '/')
            $csrfCookie.Secure = $false
            $session.Cookies.Add([uri] "$root/", $csrfCookie)
        }

        $passwordPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($Password)
        $plainPassword = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($passwordPointer)
        $requestBody = ConvertTo-Json -InputObject @{ email = $Email; password = $plainPassword } -Compress
        $loginResponse = Invoke-RestMethod -Method POST -Uri "$root/api/auth/login" -Headers $headers `
            -ContentType 'application/json' -Body $requestBody -WebSession $session -ErrorAction Stop
        if ([string]::IsNullOrWhiteSpace([string] $loginResponse.accessToken)) {
            throw 'The login API returned no access token.'
        }
        return [string] $loginResponse.accessToken
    } catch {
        throw "Supported sign-in failed for $RoleLabel. Check that the account is active and the password is current."
    } finally {
        if ($passwordPointer -ne [IntPtr]::Zero) {
            [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($passwordPointer)
        }
        $plainPassword = $null
        $requestBody = $null
        $loginResponse = $null
        $headers = $null
        $csrf = $null
        $session = $null
    }
}

if ($VerificationOnly) {
    if (-not $Apply -or $WhatIfPreference) {
        throw 'Verification-only mode requires explicit -Apply and cannot be combined with -WhatIf.'
    }
    $verificationIdentity = Test-StockFlowVerificationTarget -ApiBaseUri $ApiBaseUri `
        -DbUrl ([Environment]::GetEnvironmentVariable('DB_URL')) `
        -DbUsername ([Environment]::GetEnvironmentVariable('DB_USERNAME')) `
        -IdentityPath $VerificationIdentityPath
} elseif (-not $ApiBaseUri.IsAbsoluteUri -or $ApiBaseUri.Scheme -cne 'https' -or
    $ApiBaseUri.Host -notin @('localhost', '127.0.0.1', '::1')) {
    throw 'Demo provisioning is restricted to an HTTPS API on this machine.'
}

$manifestPath = Join-Path $PSScriptRoot 'catalogue.json'
$manifest = Get-Content -Raw -LiteralPath $manifestPath | ConvertFrom-Json
if ($manifest.categories.Count -ne 8 -or $manifest.products.Count -ne 40) {
    throw 'The demonstration catalogue manifest does not match its reviewed 8-category, 40-product shape.'
}
if (($manifest.products.sku | Sort-Object -Unique).Count -ne $manifest.products.Count -or
    ($manifest.categories.code | Sort-Object -Unique).Count -ne $manifest.categories.Count) {
    throw 'The demonstration catalogue contains duplicate identifiers.'
}

$root = $ApiBaseUri.AbsoluteUri.TrimEnd('/')
function Get-StockFlowManifestEmployeeEmail {
    param([Parameter(Mandatory = $true)][string] $Role)
    $matches = @($manifest.employees | Where-Object { [string] $_.role -ceq $Role })
    if ($matches.Count -ne 1 -or [string]::IsNullOrWhiteSpace([string] $matches[0].email)) {
        throw "The demonstration manifest does not identify exactly one $Role account."
    }
    return [string] $matches[0].email
}

$adminEmail = Read-Host 'Enter the email for the current Super Admin account'
$secret = Read-Host 'Enter the current Super Admin password (input is concealed)' -AsSecureString
$script:roleLoginEmails = @{
    superAdmin = $adminEmail
    procurementManager = Get-StockFlowManifestEmployeeEmail 'PROCUREMENT_MANAGER'
    salesManager = Get-StockFlowManifestEmployeeEmail 'SALES_MANAGER'
    inventoryManager = Get-StockFlowManifestEmployeeEmail 'INVENTORY_MANAGER'
}
try {
    $token = Get-StockFlowAccessTokenFromPassword -ApiBaseUri $ApiBaseUri -Email $adminEmail `
        -Password $secret -RoleLabel 'Super Admin' -VerificationOnly:$VerificationOnly
} finally {
    if ($null -ne $secret) { $secret.Dispose() }
}

$script:stockFlowWebSession = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
$script:tokenRoleByValue = @{}
$script:currentProvisioningTokens = @{}
$script:tokenRoleByValue[$token] = 'superAdmin'
$script:currentProvisioningTokens.superAdmin = $token
$script:lastSuperAdminReauthentication = [DateTime]::MinValue
$headers = @{ Authorization = "Bearer $token"; 'API-Version' = '1.0' }
try {
    if ($VerificationOnly) {
        $verifiedEmployee = Invoke-RestMethod -Method GET -Uri "$root/api/employees/me" -Headers $headers -ErrorAction Stop
        if ([string] $verifiedEmployee.id -cne $verificationIdentity.SuperAdminId) {
            throw 'The API runtime did not authenticate as the Super Admin bound to the verified stockflow_verify database.'
        }
        Write-Output 'Verification runtime identity: stockflow_verify V26 on 127.0.0.1:3306.'
    }
    $script:provisioningStage = 'catalogue discovery'

    function Test-StockFlowGlobalGrantEligible {
        param([string] $Role)
        return $Role -in @('INVENTORY_MANAGER', 'PROCUREMENT_MANAGER', 'SALES_MANAGER', 'AUDITOR')
    }

    function Get-StockFlowEmployeeProvisioningScope {
        param([object] $EmployeeSpec)
        $warehouseCodes = @()
        $warehouseProperty = $EmployeeSpec.PSObject.Properties['warehouses']
        if ($null -ne $warehouseProperty) { $warehouseCodes = @($warehouseProperty.Value) }
        $globalRole = $false
        $globalProperty = $EmployeeSpec.PSObject.Properties['global']
        if ($null -ne $globalProperty) { $globalRole = [bool] $globalProperty.Value }
        return [pscustomobject]@{ Warehouses = $warehouseCodes; Global = $globalRole }
    }

    function Get-StockFlowDemoMappingAction {
        param([Parameter(Mandatory = $true)][object] $Mapping,
              [Parameter(Mandatory = $true)][string] $InitializationReason)
        if ($null -eq $Mapping) { throw 'A product-warehouse mapping is required.' }
        switch ([string] $Mapping.lifecycleStatus) {
            'ENABLED' { return 'KEEP_ENABLED' }
            'RESTRICTED' {
                if ($Mapping.lifecycleReason -ceq $InitializationReason -and
                    [long] $Mapping.version -eq 0 -and $null -eq $Mapping.onHandQuantity) {
                    return 'ENABLE'
                }
                throw 'Restricted mapping is not an untouched provisioner-created initialization; no automatic override was attempted.'
            }
            'DISABLED' { throw 'Disabled mappings require an explicit correction workflow; no automatic override was attempted.' }
            default { throw "Mapping lifecycle status '$($Mapping.lifecycleStatus)' is unsupported; no automatic override was attempted." }
        }
    }

    function Get-StockFlowDemoMappingThresholds {
        param([Parameter(Mandatory = $true)][string] $Sku)
        $low = if ($Sku -eq 'DEMO-ACC-001') { '4' } elseif ($Sku -eq 'DEMO-STO-001') { '2' } else { $null }
        $reorder = if ($null -ne $low) { ([int] $low + 3).ToString() } else { $null }
        return [pscustomobject]@{ Low = $low; Reorder = $reorder }
    }

    function Test-StockFlowDemoMappingThresholdsMatch {
        param([Parameter(Mandatory = $true)][object] $Mapping,
              [AllowNull()][object] $ExpectedLow,
              [AllowNull()][object] $ExpectedReorder)
        if ($null -eq $ExpectedLow -and $null -eq $ExpectedReorder) {
            return ($null -eq $Mapping.lowStockThreshold -and $null -eq $Mapping.reorderThreshold)
        }
        if ($null -eq $ExpectedLow -or $null -eq $ExpectedReorder -or
            $null -eq $Mapping.lowStockThreshold -or $null -eq $Mapping.reorderThreshold) { return $false }
        try {
            $actualLow = [decimal]::Parse([string] $Mapping.lowStockThreshold, [Globalization.CultureInfo]::InvariantCulture)
            $actualReorder = [decimal]::Parse([string] $Mapping.reorderThreshold, [Globalization.CultureInfo]::InvariantCulture)
            $expectedLowValue = [decimal]::Parse($ExpectedLow, [Globalization.CultureInfo]::InvariantCulture)
            $expectedReorderValue = [decimal]::Parse($ExpectedReorder, [Globalization.CultureInfo]::InvariantCulture)
            return ($actualLow -eq $expectedLowValue -and $actualReorder -eq $expectedReorderValue)
        } catch {
            return $false
        }
    }

    function Ensure-StockFlowRecentSuperAdminAuthentication {
        param([string] $BearerToken)
        if (([DateTime]::UtcNow - $script:lastSuperAdminReauthentication).TotalMinutes -lt 4) { return }
        $role = $null
        if ($script:tokenRoleByValue.ContainsKey($BearerToken)) { $role = $script:tokenRoleByValue[$BearerToken] }
        if ($role -ne 'superAdmin') {
            throw 'This provisioning action requires the registered Super Admin session for recent reauthentication.'
        }

        $proof = Read-Host 'Enter the current Super Admin password for recent reauthentication (input is concealed)' -AsSecureString
        $passwordPointer = [IntPtr]::Zero
        try {
            $passwordPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($proof)
            $currentPassword = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($passwordPointer)
            Invoke-StockFlowApi POST '/api/auth/reauthenticate' @{ currentPassword = $currentPassword } $BearerToken | Out-Null
            $script:lastSuperAdminReauthentication = [DateTime]::UtcNow
        } finally {
            if ($passwordPointer -ne [IntPtr]::Zero) { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($passwordPointer) }
            $currentPassword = $null
            if ($null -ne $proof) { $proof.Dispose() }
        }
    }

    function Invoke-StockFlowApi {
        param([string] $Method, [string] $Path, [object] $Body, [string] $BearerToken = $token,
              [switch] $RetriedAfterUnauthorized)
        if ($script:tokenRoleByValue.ContainsKey($BearerToken)) {
            $tokenRole = $script:tokenRoleByValue[$BearerToken]
            if ($script:currentProvisioningTokens.ContainsKey($tokenRole)) {
                $BearerToken = $script:currentProvisioningTokens[$tokenRole]
            }
        }
        $requiresRecentReauthentication = (
            ($Path -match '^/api/employees/[^/]+/global-grants(?:\?|$)' -and $Method -in @('GET', 'POST', 'DELETE')) -or
            ($Method -in @('POST', 'PUT', 'PATCH', 'DELETE') -and
                $Path -match '^/api/(inventory/opening-stock/[^/]+/approval-decisions|purchase-orders/[^/]+/decision|sales-orders/[^/]+/approval-decisions|warehouse-transfers/[^/]+/approval-decisions|inventory/adjustments/[^/]+/approval-decisions|suppliers/[^/]+/approval-decisions|customers/[^/]+/approval-decisions)(?:\?|$)')
        )
        if ($requiresRecentReauthentication) { Ensure-StockFlowRecentSuperAdminAuthentication $BearerToken }

        $requestHeaders = @{ Authorization = "Bearer $BearerToken"; 'API-Version' = '1.0' }
        $requestUri = "$root$Path"
        $parameters = @{ Method = $Method; Uri = $requestUri; Headers = $requestHeaders; ErrorAction = 'Stop'; WebSession = $script:stockFlowWebSession }
        if ($null -ne $Body) {
            $parameters.ContentType = 'application/json'
            $parameters.Body = ConvertTo-Json -InputObject $Body -Depth 10 -Compress
        }
        $failedMethod = $Method
        $failedUri = $requestUri
        try {
            $requiresAuthenticationCsrf = $Method -notin @('GET', 'HEAD', 'TRACE', 'OPTIONS') -and
                $Path -match '^/api/(auth|employees)(?:/|$)'
            if ($requiresAuthenticationCsrf) {
                $failedMethod = 'GET'
                $failedUri = "$root/api/auth/csrf"
                $csrf = Invoke-RestMethod -Method GET -Uri $failedUri -Headers $requestHeaders `
                    -WebSession $script:stockFlowWebSession -ErrorAction Stop
                if ([string]::IsNullOrWhiteSpace([string] $csrf.headerName) -or
                    [string]::IsNullOrWhiteSpace([string] $csrf.token)) {
                    throw 'CSRF endpoint returned no usable request token.'
                }
                $requestHeaders[[string] $csrf.headerName] = [string] $csrf.token
                if ($VerificationOnly) {
                    $csrfCookie = [System.Net.Cookie]::new('XSRF-TOKEN', [string] $csrf.token, '/')
                    $csrfCookie.Secure = $false
                    $script:stockFlowWebSession.Cookies.Add([uri] "$root/", $csrfCookie)
                }
                $failedMethod = $Method
                $failedUri = $requestUri
            }
            Invoke-RestMethod @parameters
        } catch {
            $requestError = $_
            $statusCode = $null
            $responseProperty = $requestError.Exception.PSObject.Properties['Response']
            if ($null -ne $responseProperty -and $null -ne $responseProperty.Value -and
                $null -ne $responseProperty.Value.PSObject.Properties['StatusCode']) {
                $statusCode = [int] $responseProperty.Value.StatusCode
            } elseif ($requestError.Exception.Message -match '\((?<status>\d{3})\)\s*(?<reason>[^.]+)') {
                $statusCode = [int] $Matches.status
            }

            $failedEndpointPath = ([uri] $failedUri).AbsolutePath
            $tokenRetryAllowed = $failedEndpointPath -ne '/api/auth/reauthenticate'
            if ($statusCode -eq 401 -and $tokenRetryAllowed -and -not $RetriedAfterUnauthorized -and
                $script:tokenRoleByValue.ContainsKey($BearerToken)) {
                $tokenRole = $script:tokenRoleByValue[$BearerToken]
                $roleLabel = switch ($tokenRole) {
                    'superAdmin' { 'Super Admin' }
                    'procurementManager' { 'Procurement Manager' }
                    'salesManager' { 'Sales Manager' }
                    'inventoryManager' { 'Inventory Manager' }
                    default { 'current' }
                }
                $replacementPassword = Read-Host "Access token renewal for $roleLabel. Enter the current password (input is concealed)" -AsSecureString
                try {
                    $replacementToken = Get-StockFlowAccessTokenFromPassword -ApiBaseUri $ApiBaseUri `
                        -Email $script:roleLoginEmails[$tokenRole] -Password $replacementPassword `
                        -RoleLabel $roleLabel -VerificationOnly:$VerificationOnly
                    if ([string]::IsNullOrWhiteSpace($replacementToken)) { throw 'The supported login API returned an empty access token.' }
                    $script:tokenRoleByValue[$replacementToken] = $tokenRole
                    $script:currentProvisioningTokens[$tokenRole] = $replacementToken
                    if ($tokenRole -eq 'superAdmin') { $script:lastSuperAdminReauthentication = [DateTime]::MinValue }
                } finally {
                    if ($null -ne $replacementPassword) { $replacementPassword.Dispose() }
                    $replacementToken = $null
                }
                return Invoke-StockFlowApi -Method $Method -Path $Path -Body $Body `
                    -BearerToken $script:currentProvisioningTokens[$tokenRole] -RetriedAfterUnauthorized
            }

            $status = if ($null -ne $statusCode) {
                $reason = ([System.Net.HttpStatusCode] $statusCode).ToString()
                "HTTP $statusCode $reason"
            } else {
                'an HTTP request error'
            }
            $endpoint = ([uri] $failedUri).AbsolutePath
            $stage = if ([string]::IsNullOrWhiteSpace($script:provisioningStage)) { 'unspecified stage' } else { $script:provisioningStage }
            $safeDetail = ''
            $errorDetailsProperty = $requestError.PSObject.Properties['ErrorDetails']
            $errorDetailsMessage = if ($null -ne $errorDetailsProperty -and $null -ne $errorDetailsProperty.Value) {
                $errorDetailsProperty.Value.Message
            } else {
                $null
            }
            if (-not [string]::IsNullOrWhiteSpace($errorDetailsMessage)) {
                try {
                    $problem = $errorDetailsMessage | ConvertFrom-Json -ErrorAction Stop
                    $detailProperty = $problem.PSObject.Properties['detail']
                    $titleProperty = $problem.PSObject.Properties['title']
                    $detail = if ($null -ne $detailProperty -and $detailProperty.Value) {
                        [string] $detailProperty.Value
                    } elseif ($null -ne $titleProperty) {
                        [string] $titleProperty.Value
                    } else {
                        ''
                    }
                    if ($detail) {
                        $detail = $detail -replace '(?i)Bearer\s+\S+', 'Bearer [redacted]' `
                            -replace 'eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+', '[redacted]' `
                            -replace '(?i)(authorization|token|credential|password|secret|activation.?code)\s*[:=]\s*[^,;\s]+', '$1=[redacted]' `
                            -replace '[\r\n\t]+', ' '
                        $detail = $detail.Trim()
                        if ($detail.Length -gt 240) { $detail = $detail.Substring(0, 240) }
                        $safeDetail = "; server detail: $detail"
                    }
                } catch {
                    $safeDetail = ''
                }
            }
            throw "StockFlow API request failed during '$stage': $failedMethod $endpoint returned $status$safeDetail."
        }
    }

    function Get-StockFlowPageItems {
        param([string] $Path, [string] $CollectionProperty, [string] $TotalProperty)
        $page = 0
        $all = [System.Collections.Generic.List[object]]::new()
        do {
            $separator = if ($Path.Contains('?')) { '&' } else { '?' }
            $response = Invoke-StockFlowApi GET "${Path}${separator}page=$page&size=100" $null
            foreach ($item in $response.$CollectionProperty) { $all.Add($item) }
            $total = [long] $response.$TotalProperty
            $page++
        } while ($all.Count -lt $total)
        return $all.ToArray()
    }

    $allCategories = Get-StockFlowPageItems '/api/categories' 'items' 'total'
    $allProducts = Get-StockFlowPageItems '/api/products' 'items' 'total'
    $categoryByCode = @{}
    foreach ($category in $allCategories) { $categoryByCode[$category.code] = $category }
    $productBySku = @{}
    foreach ($product in $allProducts) { $productBySku[$product.sku] = $product }

    $newCategories = @($manifest.categories | Where-Object { -not $categoryByCode.ContainsKey($_.code) })
    $newProducts = @($manifest.products | Where-Object { -not $productBySku.ContainsKey($_.sku) })
    Write-Output ("Organization: {0}; currency {1}; zone {2}" -f $manifest.organization, $manifest.currency, $manifest.timeZone)
    Write-Output ("Existing demonstration catalogue records: {0} categories, {1} products" -f ($manifest.categories.Count - $newCategories.Count), ($manifest.products.Count - $newProducts.Count))
    Write-Output ("New records planned: {0} categories, {1} products" -f $newCategories.Count, $newProducts.Count)
    Write-Output ("Additional synthetic stages: {0} warehouses, {1} employee accounts, {2} suppliers, {3} customers, {4} offers, and {5} product-warehouse mappings." -f $manifest.warehouses.Count,$manifest.employees.Count,$manifest.suppliers.Count,$manifest.customers.Count,$manifest.offers.Count,($manifest.warehouses.Count * $manifest.products.Count))
    if (-not $Apply) { Write-Output 'Preview only. Re-run with -Apply after reviewing the target database and taking a protected backup.'; return }
    if ($WhatIfPreference) { Write-Output 'WhatIf requested; no records were written.'; return }

    if ($VerificationOnly) {
        $confirmation = Read-Host 'Type RUN STOCKFLOW VERIFY POPULATION to confirm this isolated stockflow_verify execution'
        if ($confirmation -cne 'RUN STOCKFLOW VERIFY POPULATION') { throw 'Verification provisioning confirmation did not match.' }
    } else {
        if ([string]::IsNullOrWhiteSpace($TargetBackupPath) -or -not (Test-Path -LiteralPath $TargetBackupPath -PathType Leaf)) {
            throw 'Apply requires -TargetBackupPath pointing to a verified protected backup of stockflow_local.'
        }
        $configuredDbUrl = [Environment]::GetEnvironmentVariable('DB_URL')
        if ([string]::IsNullOrWhiteSpace($configuredDbUrl)) {
            throw 'Apply requires DB_URL to be explicitly set in this PowerShell session to the verified local stockflow_local URL.'
        }
        if ($configuredDbUrl -notmatch '^jdbc:mysql://127\.0\.0\.1:3306/stockflow_local(?:\?|$)') {
            throw 'Apply is refused because configured DB_URL does not identify native stockflow_local on 127.0.0.1:3306.'
        }

        Write-Output 'Persistent target: stockflow_local on native MySQL at 127.0.0.1:3306.'
        Write-Output ("Verified backup file: {0}" -f (Resolve-Path -LiteralPath $TargetBackupPath).Path)
        $confirmation = Read-Host 'Type POPULATE STOCKFLOW LOCAL DEMO DATA only after inspecting existing records, verifying this live database identity, and validating the protected backup'
        if ($confirmation -cne 'POPULATE STOCKFLOW LOCAL DEMO DATA') { throw 'Provisioning confirmation did not match.' }
    }

    $script:provisioningStage = 'category provisioning'
    foreach ($category in $manifest.categories) {
        if ($categoryByCode.ContainsKey($category.code)) {
            $existing = $categoryByCode[$category.code]
            if ($existing.name -cne $category.name -or $existing.description -cne 'Synthetic StockFlow demonstration catalogue record.') { throw "Existing category $($category.code) differs from the manifest; no overwrite was attempted." }
            if ($existing.status -cne 'ACTIVE') { throw "Existing category $($category.code) is not active; it was left unchanged." }
            continue
        }
        if ($PSCmdlet.ShouldProcess("category $($category.code)", 'Create through StockFlow API')) {
            $created = Invoke-StockFlowApi POST '/api/categories' @{ code = $category.code; name = $category.name; description = 'Synthetic StockFlow demonstration catalogue record.' }
            $categoryByCode[$created.code] = $created
        }
    }

    $script:provisioningStage = 'product provisioning'
    foreach ($entry in $manifest.products) {
        $category = $categoryByCode[$entry.category]
        if ($null -eq $category) { throw "Required category $($entry.category) is unavailable." }
        if ($productBySku.ContainsKey($entry.sku)) {
            $existing = $productBySku[$entry.sku]
            if ($existing.name -cne $entry.name -or $existing.categoryId -cne $category.id -or $existing.baseUnitCode -cne 'PCS' -or
                $existing.description -cne 'Fictional B2B electronics distribution demonstration product.' -or
                $existing.brand -cne $entry.brand -or $existing.modelNumber -cne $entry.model) {
                throw "Existing product $($entry.sku) differs from the manifest; no overwrite was attempted."
            }
            if ($existing.status -eq 'DRAFT') {
                if ($PSCmdlet.ShouldProcess("product $($entry.sku)", 'Activate interrupted demonstration product through StockFlow API')) {
                    $productBySku[$entry.sku] = Invoke-StockFlowApi POST "/api/products/$($existing.id)/activation" @{ expectedVersion = $existing.version }
                }
            }
            continue
        }
        if ($PSCmdlet.ShouldProcess("product $($entry.sku)", 'Create and activate through StockFlow API')) {
            $created = Invoke-StockFlowApi POST '/api/products' @{
                sku = $entry.sku; name = $entry.name; categoryId = $category.id; baseUnitCode = 'PCS'
                description = 'Fictional B2B electronics distribution demonstration product.'
                brand = $entry.brand; manufacturer = $entry.brand; modelNumber = $entry.model
            }
            if ($created.status -eq 'DRAFT') {
                $created = Invoke-StockFlowApi POST "/api/products/$($created.id)/activation" @{ expectedVersion = $created.version }
            }
            $productBySku[$created.sku] = $created
        }
    }

    $script:provisioningStage = 'warehouse provisioning'
    foreach ($warehouseSpec in $manifest.warehouses) {
        $matching = Invoke-StockFlowApi GET ("/api/warehouses?query={0}&size=100" -f [uri]::EscapeDataString($warehouseSpec.name)) $null
        $warehouse = @($matching.content | Where-Object { $_.name -ceq $warehouseSpec.name }) | Select-Object -First 1
        if ($null -eq $warehouse) {
            if (-not $Apply -or $WhatIfPreference) { continue }
            if (-not $PSCmdlet.ShouldProcess("warehouse $($warehouseSpec.code)", 'Create through StockFlow API')) { continue }
            $warehouse = Invoke-StockFlowApi POST '/api/warehouses' @{
                name = $warehouseSpec.name; type = 'DISTRIBUTION_CENTER';
                description = 'Synthetic StockFlow demonstration distribution site.';
                addressLine1 = '100 Demonstration Park'; city = $warehouseSpec.city; state = $warehouseSpec.state;
                postalCode = $warehouseSpec.postalCode; timeZone = $manifest.timeZone
            }
        } elseif ($warehouse.city -cne $warehouseSpec.city -or $warehouse.state -cne $warehouseSpec.state -or $warehouse.type -cne 'DISTRIBUTION_CENTER') {
            throw "Existing warehouse $($warehouseSpec.code) conflicts with the manifest; no overwrite was attempted."
        }
        if ($warehouse.description -cne 'Synthetic StockFlow demonstration distribution site.') {
            throw "Existing warehouse $($warehouseSpec.code) has no matching synthetic description marker."
        }
        if ($Apply -and -not $WhatIfPreference -and $warehouse.lifecycleStatus -eq 'DRAFT') {
            $warehouse = Invoke-StockFlowApi POST "/api/warehouses/$($warehouse.id)/activate" @{ expectedVersion = $warehouse.version }
        }
        if ($Apply -and $warehouse.lifecycleStatus -ne 'ACTIVE') { throw "Warehouse $($warehouseSpec.code) is not active." }
    }

    $script:provisioningStage = 'synthetic employee and role provisioning'
    $employeePage = Invoke-StockFlowApi GET '/api/employees?search=DEMO-EMP&size=100' $null
    $employeesByCode = @{}
    foreach ($employee in $employeePage.items) { $employeesByCode[$employee.employeeCode] = $employee }
    $warehouses = @{}
    foreach ($warehouseSpec in $manifest.warehouses) {
        $found = Invoke-StockFlowApi GET ("/api/warehouses?query={0}&size=100" -f [uri]::EscapeDataString($warehouseSpec.name)) $null
        $warehouse = @($found.content | Where-Object { $_.name -ceq $warehouseSpec.name }) | Select-Object -First 1
        if ($null -ne $warehouse) { $warehouses[$warehouseSpec.code] = $warehouse }
    }
    $activationPending = $false
    foreach ($employeeSpec in $manifest.employees) {
        $employee = $employeesByCode[$employeeSpec.code]
        $employeeScope = Get-StockFlowEmployeeProvisioningScope $employeeSpec
        $employeeCreatedThisRun = $false
        $employeeAssignmentsReady = $true
        if ($null -eq $employee) {
            if (-not $Apply -or $WhatIfPreference) { $activationPending = $true; continue }
            if (-not $PSCmdlet.ShouldProcess("employee $($employeeSpec.code)", 'Create through employee administration API')) { continue }
            $employee = Invoke-StockFlowApi POST '/api/employees' @{
                employeeCode = $employeeSpec.code; email = $employeeSpec.email; firstName = $employeeSpec.firstName
                lastName = $employeeSpec.lastName; designation = 'Demonstration account'
            }
            $employeesByCode[$employee.employeeCode] = $employee
            $employeeCreatedThisRun = $true
        }
        if ($employee.email -cne $employeeSpec.email -or $employee.firstName -cne $employeeSpec.firstName -or $employee.designation -cne 'Demonstration account') {
            throw "Existing employee $($employeeSpec.code) conflicts with the manifest; no overwrite was attempted."
        }
        foreach ($warehouseCode in $employeeScope.Warehouses) {
            $warehouse = $warehouses[$warehouseCode]
            if ($null -eq $warehouse) { $activationPending = $true; $employeeAssignmentsReady = $false; continue }
            $history = Invoke-StockFlowApi GET "/api/employees/$($employee.id)/assignment-history" $null
            $assigned = @($history | Where-Object { $_.warehouseId -eq $warehouse.id -and $null -eq $_.revokedAt })
            if ($assigned.Count -eq 0 -and $Apply -and -not $WhatIfPreference) {
                Invoke-StockFlowApi POST "/api/employees/$($employee.id)/warehouse-assignments" @{ warehouseId = $warehouse.id } | Out-Null
                $history = Invoke-StockFlowApi GET "/api/employees/$($employee.id)/assignment-history" $null
                $assigned = @($history | Where-Object { $_.warehouseId -eq $warehouse.id -and $null -eq $_.revokedAt })
            }
            $roleExists = @($assigned | Where-Object { $_.role -eq $employeeSpec.role }).Count -gt 0
            if (-not $roleExists -and $assigned.Count -gt 0 -and $Apply -and -not $WhatIfPreference) {
                Invoke-StockFlowApi POST "/api/employees/$($employee.id)/role-assignments" @{ role = $employeeSpec.role; warehouseId = $warehouse.id } | Out-Null
            }
        }
        if ($employeeSpec.role -eq 'SUPER_ADMIN' -and $employee.lifecycleStatus -eq 'ACTIVE' -and $Apply -and -not $WhatIfPreference) {
            $history = Invoke-StockFlowApi GET "/api/employees/$($employee.id)/assignment-history" $null
            if (-not @($history | Where-Object { $_.role -eq 'SUPER_ADMIN' -and $null -eq $_.warehouseId -and $null -eq $_.revokedAt }).Count) {
                Invoke-StockFlowApi POST "/api/employees/$($employee.id)/role-assignments" @{ role = 'SUPER_ADMIN' } | Out-Null
            }
        }
        if ($employeeScope.Global -and (Test-StockFlowGlobalGrantEligible $employeeSpec.role) -and
            $employee.lifecycleStatus -eq 'ACTIVE' -and $Apply -and -not $WhatIfPreference) {
            $grants = Invoke-StockFlowApi GET "/api/employees/$($employee.id)/global-grants" $null
            if (-not @($grants | Where-Object { $_.role -eq $employeeSpec.role -and $null -eq $_.revokedAt }).Count) {
                Invoke-StockFlowApi POST "/api/employees/$($employee.id)/global-grants" @{ role = $employeeSpec.role; reason = 'Approved synthetic demonstration role.' } | Out-Null
            }
        }
        if ($employeeCreatedThisRun -and $employeeAssignmentsReady) {
            Invoke-StockFlowApi POST "/api/employees/$($employee.id)/activation-requests" $null | Out-Null
        }
        if ($employee.lifecycleStatus -ne 'ACTIVE') { $activationPending = $true }
    }
    if ($Apply -and $activationPending) {
        Write-Output 'Synthetic employee accounts are pending activation. Complete their emailed activation through the configured local test mailbox, then rerun this command. No transaction stages were attempted.'
        return
    }

    $script:provisioningStage = 'product commercial configuration'
    $productsForConfiguration = Get-StockFlowPageItems '/api/products' 'items' 'total'
    $productsBySku = @{}
    foreach ($entry in $manifest.products) {
        $product = @($productsForConfiguration | Where-Object { $_.sku -ceq $entry.sku }) | Select-Object -First 1
        if ($null -eq $product) { throw "Product $($entry.sku) is missing after catalogue provisioning." }
        $productsBySku[$entry.sku] = $product
        $defaults = $manifest.commercialDefaults.($entry.category)
        $ordinal = [int] $entry.sku.Substring($entry.sku.Length - 3) - 1
        $cost = '{0}.00' -f ([int] $defaults.cost + $ordinal * [int] $defaults.costStep)
        $selling = '{0}.00' -f ([int] $defaults.selling + $ordinal * [int] $defaults.sellingStep)
        $commercial = Invoke-StockFlowApi GET "/api/products/$($product.id)/commercial" $null
        if ($null -eq $commercial.purchaseReferenceCost) {
            $commercial = Invoke-StockFlowApi PUT "/api/products/$($product.id)/commercial/purchase-reference-cost" @{
                value = $cost; expectedVersion = $commercial.version; reason = 'Set fictional demonstration purchase reference cost.'
            }
        } elseif ([decimal] $commercial.purchaseReferenceCost -ne [decimal] $cost) {
            throw "Product $($entry.sku) has a conflicting purchase reference cost; it was left unchanged."
        }
        if ($null -eq $commercial.standardSellingPrice) {
            $commercial = Invoke-StockFlowApi PUT "/api/products/$($product.id)/commercial/standard-selling-price" @{
                value = $selling; expectedVersion = $commercial.version; reason = 'Set fictional demonstration selling price.'
            }
        } elseif ([decimal] $commercial.standardSellingPrice -ne [decimal] $selling) {
            throw "Product $($entry.sku) has a conflicting standard selling price; it was left unchanged."
        }
        if ($commercial.taxTreatment -eq 'UNCONFIGURED') {
            $commercial = Invoke-StockFlowApi PUT "/api/products/$($product.id)/tax-classification" @{
                treatment = 'TAXABLE'; rate = '18'; hsn = $defaults.hsn; expectedVersion = $commercial.version;
                reason = 'Set synthetic demonstration tax classification using supported product fields.'
            }
        } elseif ($commercial.taxTreatment -ne 'TAXABLE' -or [decimal] $commercial.gstRate -ne 18 -or $commercial.hsn -cne $defaults.hsn) {
            throw "Product $($entry.sku) has conflicting tax configuration; it was left unchanged."
        }
    }

    $script:provisioningStage = 'employee activation and role-token setup'
    $procurementInput = Read-Host 'Enter the activated synthetic Procurement Manager password (concealed)' -AsSecureString
    try {
        $procurementToken = Get-StockFlowAccessTokenFromPassword -ApiBaseUri $ApiBaseUri `
            -Email $script:roleLoginEmails.procurementManager -Password $procurementInput `
            -RoleLabel 'Procurement Manager' -VerificationOnly:$VerificationOnly
    } finally { if ($null -ne $procurementInput) { $procurementInput.Dispose() } }
    $script:tokenRoleByValue[$procurementToken] = 'procurementManager'
    $script:currentProvisioningTokens.procurementManager = $procurementToken
    $salesInput = Read-Host 'Enter the activated synthetic Sales Manager password (concealed)' -AsSecureString
    try {
        $salesToken = Get-StockFlowAccessTokenFromPassword -ApiBaseUri $ApiBaseUri `
            -Email $script:roleLoginEmails.salesManager -Password $salesInput `
            -RoleLabel 'Sales Manager' -VerificationOnly:$VerificationOnly
    } finally { if ($null -ne $salesInput) { $salesInput.Dispose() } }
    $script:tokenRoleByValue[$salesToken] = 'salesManager'
    $script:currentProvisioningTokens.salesManager = $salesToken
    $inventoryInput = Read-Host 'Enter the activated synthetic Inventory Manager password (concealed)' -AsSecureString
    try {
        $inventoryToken = Get-StockFlowAccessTokenFromPassword -ApiBaseUri $ApiBaseUri `
            -Email $script:roleLoginEmails.inventoryManager -Password $inventoryInput `
            -RoleLabel 'Inventory Manager' -VerificationOnly:$VerificationOnly
    } finally { if ($null -ne $inventoryInput) { $inventoryInput.Dispose() } }
    $script:tokenRoleByValue[$inventoryToken] = 'inventoryManager'
    $script:currentProvisioningTokens.inventoryManager = $inventoryToken
    $adminForApproval = $token
    $headers = @{ Authorization = "Bearer $inventoryToken"; 'API-Version' = '1.0' }

    $script:provisioningStage = 'product-warehouse mappings and opening stock'
    $mappingInitializationReason = 'Create synthetic demonstration product warehouse mapping.'
    foreach ($warehouseSpec in $manifest.warehouses) {
        $warehouse = $warehouses[$warehouseSpec.code]
        if ($null -eq $warehouse) { throw "Warehouse $($warehouseSpec.code) is unavailable." }
        foreach ($entry in $manifest.products) {
            $mappingPage = Invoke-StockFlowApi GET ("/api/product-warehouse-mappings?warehouseId={0}&productId={1}&page=0&size=100" -f $warehouse.id,$productsBySku[$entry.sku].id) $null $inventoryToken
            $mapping = @($mappingPage.content | Where-Object { $_.warehouseId -eq $warehouse.id -and $_.productId -eq $productsBySku[$entry.sku].id }) | Select-Object -First 1
            if ($null -eq $mapping) {
                $mapping = Invoke-StockFlowApi POST '/api/product-warehouse-mappings' @{
                    productId = $productsBySku[$entry.sku].id; warehouseId = $warehouse.id;
                    reason = $mappingInitializationReason
                } $inventoryToken
            }
            $mappingAction = Get-StockFlowDemoMappingAction $mapping $mappingInitializationReason
            if ($mappingAction -eq 'ENABLE') {
                $mapping = Invoke-StockFlowApi POST "/api/product-warehouse-mappings/$($mapping.id)/enable" @{
                    expectedVersion = $mapping.version; reason = 'Enable synthetic demonstration inventory mapping.'
                } $inventoryToken
            }
            if ($mapping.lifecycleStatus -ne 'ENABLED') { throw "Mapping for $($entry.sku) at $($warehouseSpec.code) did not become enabled." }
            $thresholds = Get-StockFlowDemoMappingThresholds $entry.sku
            if (-not (Test-StockFlowDemoMappingThresholdsMatch $mapping $thresholds.Low $thresholds.Reorder)) {
                if ($null -eq $mapping.lowStockThreshold -and $null -eq $mapping.reorderThreshold -and
                    $null -ne $thresholds.Low -and $null -ne $thresholds.Reorder) {
                    $mapping = Invoke-StockFlowApi PUT "/api/product-warehouse-mappings/$($mapping.id)/thresholds" @{
                        lowStockThreshold = $thresholds.Low; reorderThreshold = $thresholds.Reorder;
                        expectedVersion = $mapping.version; reason = 'Configure synthetic demonstration stock alert thresholds.'
                    } $inventoryToken
                } else {
                    throw "Existing alert thresholds for $($entry.sku) at $($warehouseSpec.code) conflict with the demonstration configuration."
                }
            }

            $balances = Invoke-StockFlowApi GET ("/api/inventory/balances?warehouseId={0}&page=0&size=100" -f $warehouse.id) $null $inventoryToken
            $balance = @($balances.content | Where-Object { $_.mappingId -eq $mapping.id }) | Select-Object -First 1
            if ($null -eq $balance) { throw "Inventory balance for mapping $($mapping.id) is unavailable." }
            $target = if ($entry.sku -eq 'DEMO-LAP-001') { [decimal] 12 }
                elseif ($entry.sku -eq 'DEMO-ACC-001' -and $warehouseSpec.code -in @('DEMO-WH-HYD', 'DEMO-WH-BLR')) { [decimal] 3 }
                elseif ($entry.sku -eq 'DEMO-STO-001' -and $warehouseSpec.code -eq 'DEMO-WH-BLR') { [decimal] 1 }
                else { [decimal] 0 }
            $existingPhysical = [decimal] $balance.physicalQuantity
            if ($target -gt 0) {
                $openingPage = Invoke-StockFlowApi GET ("/api/inventory/opening-stock?warehouseId={0}&page=0&size=100" -f $warehouse.id) $null $inventoryToken
                $related = @($openingPage.content | Where-Object { $_.mappingId -eq $mapping.id })
                $openingAction = Get-StockFlowOpeningStockAction $related ([string] $mapping.id) `
                    ([string] $warehouse.id) $target $existingPhysical
                if ($openingAction -eq 'CREATE') {
                    $commercial = Invoke-StockFlowApi GET "/api/products/$($productsBySku[$entry.sku].id)/commercial" $null
                    $opening = Invoke-StockFlowApi POST '/api/inventory/opening-stock' @{
                        mappingId = $mapping.id; warehouseId = $warehouse.id; quantity = $target.ToString('0.######');
                        unitCost = ([decimal] $commercial.purchaseReferenceCost).ToString('0.00');
                        expectedBalanceVersion = $balance.balanceVersion; idempotencyKey = [guid]::NewGuid();
                        reason = 'Post synthetic demonstration opening inventory.'
                    } $inventoryToken
                } else {
                    $opening = @($related | Where-Object {
                        $_.reason -ceq 'Post synthetic demonstration opening inventory.' -and
                        $_.status -in @('PENDING', 'APPROVED') -and [decimal] $_.quantity -eq $target
                    }) | Select-Object -First 1
                }
                if ($opening.status -eq 'PENDING') {
                    Invoke-StockFlowApi POST "/api/inventory/opening-stock/$($opening.id)/approval-decisions" @{
                        outcome = 'APPROVED'; expectedVersion = $opening.version; reason = 'Independent approval of demonstration opening stock.'
                    } $adminForApproval | Out-Null
                } elseif ($opening.status -notin @('APPROVED')) {
                    throw "Opening stock for $($entry.sku) has unexpected status $($opening.status)."
                }
            }
        }
    }

    $expectedDemoProductIds = @($manifest.products | ForEach-Object { [string] $productsBySku[$_.sku].id })
    $verifiedMappingPairs = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($warehouseSpec in $manifest.warehouses) {
        $warehouse = $warehouses[$warehouseSpec.code]
        $warehouseMappings = Get-StockFlowPageItems ("/api/product-warehouse-mappings?warehouseId={0}" -f $warehouse.id) 'content' 'totalElements'
        $demoMappings = @($warehouseMappings | Where-Object { $expectedDemoProductIds -contains [string] $_.productId })
        if ($demoMappings.Count -ne $manifest.products.Count) {
            throw "Expected $($manifest.products.Count) demonstration mappings at $($warehouseSpec.code); found $($demoMappings.Count)."
        }
        foreach ($entry in $manifest.products) {
            $productId = [string] $productsBySku[$entry.sku].id
            $matches = @($demoMappings | Where-Object { [string] $_.productId -eq $productId -and [string] $_.warehouseId -eq [string] $warehouse.id })
            if ($matches.Count -ne 1) { throw "Expected exactly one mapping for $($entry.sku) at $($warehouseSpec.code)." }
            $verifiedMapping = $matches[0]
            if ($verifiedMapping.lifecycleStatus -ne 'ENABLED') { throw "Mapping for $($entry.sku) at $($warehouseSpec.code) is not enabled." }
            $thresholds = Get-StockFlowDemoMappingThresholds $entry.sku
            if (-not (Test-StockFlowDemoMappingThresholdsMatch $verifiedMapping $thresholds.Low $thresholds.Reorder)) {
                throw "Mapping thresholds for $($entry.sku) at $($warehouseSpec.code) do not match the demonstration configuration."
            }
            [void] $verifiedMappingPairs.Add("$productId/$($warehouse.id)")
        }
    }
    if ($verifiedMappingPairs.Count -ne ($manifest.products.Count * $manifest.warehouses.Count)) {
        throw 'The complete 120 product-warehouse demonstration mapping set could not be verified.'
    }

    $suppliersByCode = @{}
    $script:provisioningStage = 'supplier provisioning and approval'
    foreach ($spec in $manifest.suppliers) {
        $search = Invoke-StockFlowApi GET ("/api/suppliers?search={0}&page=0&size=100" -f [uri]::EscapeDataString($spec.name)) $null $procurementToken
        $supplier = @($search.content | Where-Object { $_.legalName -ceq $spec.name }) | Select-Object -First 1
        if ($null -eq $supplier) {
            $supplier = Invoke-StockFlowApi POST '/api/suppliers' @{
                legalName = $spec.name; tradingName = $spec.name; supplierType = $spec.type;
                gstRegistrationStatus = 'UNREGISTERED'; description = 'Fictional demonstration supplier.';
                paymentTermType = 'IMMEDIATE'; leadTimeDays = $spec.leadTimeDays; minimumOrderValue = '0.00'
            } $procurementToken
        }
        $supplier = Invoke-StockFlowApi GET "/api/suppliers/$($supplier.id)" $null $procurementToken
        if ($supplier.legalName -cne $spec.name -or $supplier.gstRegistrationStatus -ne 'UNREGISTERED' -or
            $supplier.supplierType -ne $spec.type -or $supplier.description -cne 'Fictional demonstration supplier.') {
            throw "Existing supplier $($spec.code) conflicts with the manifest; no overwrite was attempted."
        }
        $syntheticEmail = "{0}@demo.example.invalid" -f $spec.code.ToLowerInvariant()
        if (-not @($supplier.contacts | Where-Object { $_.active -and $_.primary -and $_.email -ceq $syntheticEmail }).Count) {
            Invoke-StockFlowApi POST "/api/suppliers/$($supplier.id)/contacts" @{
                name = "Demo contact $($spec.code)"; designation = 'Account desk'; email = $syntheticEmail; primary = $true
            } $procurementToken | Out-Null
        }
        if (-not @($supplier.addresses | Where-Object { $_.active -and $_.type -eq 'REGISTERED' }).Count) {
            Invoke-StockFlowApi POST "/api/suppliers/$($supplier.id)/addresses" @{
                type = 'REGISTERED'; line1 = '100 Demonstration Park'; city = 'Hyderabad';
                state = 'Telangana'; postalCode = '500081'; defaultAddress = $true
            } $procurementToken | Out-Null
        }
        $supplier = Invoke-StockFlowApi GET "/api/suppliers/$($supplier.id)" $null $procurementToken
        if ($supplier.lifecycleStatus -eq 'DRAFT') {
            $supplier = Invoke-StockFlowApi POST "/api/suppliers/$($supplier.id)/approval-submissions" @{ expectedVersion = $supplier.version } $procurementToken
        }
        if ($supplier.lifecycleStatus -eq 'PENDING_APPROVAL') {
            $supplier = Invoke-StockFlowApi POST "/api/suppliers/$($supplier.id)/approval-decisions" @{
                submittedVersion = $supplier.version; decision = 'APPROVED'; reason = 'Independent approval of fictional demonstration supplier.'
            }
        }
        if ($supplier.lifecycleStatus -ne 'ACTIVE') { throw "Supplier $($spec.code) is not active after its approval workflow." }
        $suppliersByCode[$spec.code] = $supplier
    }

    $customersByCode = @{}
    $script:provisioningStage = 'customer provisioning and approval'
    foreach ($spec in $manifest.customers) {
        $search = Invoke-StockFlowApi GET ("/api/customers?search={0}&page=0&size=100" -f [uri]::EscapeDataString($spec.name)) $null $salesToken
        $customer = @($search.content | Where-Object { $_.legalName -ceq $spec.name }) | Select-Object -First 1
        if ($null -eq $customer) {
            $address = '100 Demonstration Park'
            $customer = Invoke-StockFlowApi POST '/api/customers' @{
                legalName = $spec.name; contactName = "Demo purchasing desk $($spec.code)";
                paymentTerms = 'Immediate'; billingLine1 = $address; billingCity = $spec.city; billingState = $spec.state; billingPostalCode = $spec.postalCode;
                shippingLine1 = $address; shippingCity = $spec.city; shippingState = $spec.state; shippingPostalCode = $spec.postalCode
            } $salesToken
        }
        $contactMarker = "Demo purchasing desk $($spec.code)"
        if ($customer.legalName -cne $spec.name -or $customer.contactName -cne $contactMarker -or $customer.paymentTerms -cne 'Immediate') {
            throw "Existing customer $($spec.code) conflicts with the manifest; no overwrite was attempted."
        }
        if ($customer.status -eq 'DRAFT') {
            $customer = Invoke-StockFlowApi POST "/api/customers/$($customer.id)/approval-submissions" @{ expectedVersion = $customer.version } $salesToken
        }
        if ($customer.status -eq 'PENDING_APPROVAL') {
            $customer = Invoke-StockFlowApi POST "/api/customers/$($customer.id)/approval-decisions" @{
                expectedVersion = $customer.version; outcome = 'APPROVED'; reason = 'Independent approval of fictional demonstration customer.'
            }
        }
        if ($customer.status -ne 'ACTIVE') { throw "Customer $($spec.code) is not active after its approval workflow." }
        $customersByCode[$spec.code] = $customer
    }

    $productsBySku = @{}
    $allProducts = Get-StockFlowPageItems '/api/products' 'items' 'total'
    foreach ($product in $allProducts) { if ($product.sku -like 'DEMO-*') { $productsBySku[$product.sku] = $product } }
    $script:provisioningStage = 'supplier offers and procurement'
    foreach ($offerSpec in $manifest.offers) {
        $supplier = $suppliersByCode[$offerSpec.supplier]
        $product = $productsBySku[$offerSpec.sku]
        if ($null -eq $supplier -or $null -eq $product) { throw "Offer dependency missing for $($offerSpec.supplier)/$($offerSpec.sku)." }
        $offers = Invoke-StockFlowApi GET ("/api/supplier-offers?supplierId={0}&productId={1}&page=0&size=100" -f $supplier.id,$product.id) $null $procurementToken
        $offer = @($offers.content | Where-Object { $_.supplierId -eq $supplier.id -and $_.productId -eq $product.id }) | Select-Object -First 1
        if ($null -eq $offer) {
            $offer = Invoke-StockFlowApi POST '/api/supplier-offers' @{
                supplierId = $supplier.id; productId = $product.id; purchaseUnitCode = 'PCS';
                supplierProductCode = $offerSpec.sku; supplierProductDescription = $product.name;
                minimumOrderQuantity = '1'; orderIncrement = '1'; leadTimeDays = 10
            } $procurementToken
        }
        if ($offer.supplierProductCode -cne $offerSpec.sku -or $offer.productName -cne $product.name) {
            throw "Existing supplier offer for $($offerSpec.sku) conflicts with the synthetic manifest marker."
        }
        if ($offer.lifecycleStatus -in @('DRAFT', 'INACTIVE')) {
            if ($null -eq $offer.currentQuotationId) {
                $expiry = [DateTime]::UtcNow.AddDays(90).ToString('o')
                Invoke-StockFlowApi PUT "/api/supplier-offers/$($offer.id)/quotation" @{
                    supplierReference = "QUOTE-$($offerSpec.sku)"; pricePerPurchaseUnit = $offerSpec.price;
                    priceBasis = 'TAX_EXCLUSIVE'; expiresAt = $expiry; commercialNotes = 'Fictional demo quotation.';
                    expectedOfferVersion = $offer.version; reason = 'Synthetic demonstration commercial quotation.'
                } $procurementToken | Out-Null
            }
            $offer = Invoke-StockFlowApi GET "/api/supplier-offers/$($offer.id)" $null $procurementToken
            if ($offer.lifecycleStatus -in @('DRAFT', 'INACTIVE')) {
                $offer = Invoke-StockFlowApi POST "/api/supplier-offers/$($offer.id)/activate" @{ expectedVersion = $offer.version; reason = 'Activate synthetic demo supplier offer.' } $procurementToken
            }
        }
        if ($offer.lifecycleStatus -ne 'ACTIVE') { throw "Supplier offer $($offerSpec.sku) is not active." }
    }

    $warehouse = $warehouses['DEMO-WH-HYD']
    $offerSpec = $manifest.offers[0]
    $supplier = $suppliersByCode[$offerSpec.supplier]
    $product = $productsBySku[$offerSpec.sku]
    $offers = Invoke-StockFlowApi GET ("/api/supplier-offers?supplierId={0}&productId={1}&page=0&size=100" -f $supplier.id,$product.id) $null $procurementToken
    $offer = @($offers.content | Where-Object { $_.supplierId -eq $supplier.id -and $_.productId -eq $product.id -and $_.lifecycleStatus -eq 'ACTIVE' }) | Select-Object -First 1
    if ($null -eq $offer) { throw 'The activated synthetic laptop offer is unavailable.' }

    $poReason = 'DEMO M8.1.01: Hyderabad laptop procurement with partial receipt.'
    $purchasePage = Invoke-StockFlowApi GET ("/api/purchase-orders?warehouseId={0}&supplierId={1}&page=0&size=100" -f $warehouse.id,$supplier.id) $null $procurementToken
    $purchase = @($purchasePage.content | Where-Object { $_.reason -ceq $poReason }) | Select-Object -First 1
    if ($null -eq $purchase) {
        $purchase = Invoke-StockFlowApi POST '/api/purchase-orders' @{
            supplierId = $supplier.id; warehouseId = $warehouse.id; expectedDeliveryDate = [DateTime]::Today.AddDays(14).ToString('yyyy-MM-dd');
            idempotencyKey = [guid]::NewGuid(); reason = $poReason;
            lines = @(@{ supplierOfferId = $offer.id; quantity = '10'; discountPercent = '0' })
        } $procurementToken
    }
    if ($purchase.status -eq 'DRAFT') {
        $purchase = Invoke-StockFlowApi POST "/api/purchase-orders/$($purchase.id)/submit" @{ expectedVersion = $purchase.version; reason = 'Submit fictional Hyderabad procurement.' } $procurementToken
    }
    if ($purchase.status -eq 'PENDING_APPROVAL') {
        $purchase = Invoke-StockFlowApi POST "/api/purchase-orders/$($purchase.id)/decision" @{ outcome = 'APPROVED'; expectedVersion = $purchase.version; reason = 'Independent Super Admin approval for synthetic procurement.' } $adminForApproval
    }
    if ($purchase.status -in @('APPROVED', 'PARTIALLY_RECEIVED')) {
        $purchase = Invoke-StockFlowApi GET "/api/purchase-orders/$($purchase.id)" $null $procurementToken
        $purchaseLine = $purchase.lines | Select-Object -First 1
        $receipts = Invoke-StockFlowApi GET ("/api/goods-receipts?warehouseId={0}&purchaseOrderId={1}&page=0&size=100" -f $warehouse.id,$purchase.id) $null $inventoryToken
        $received = Get-StockFlowAcceptedReceiptQuantity $receipts.content
        if ($received -eq 0) {
            Invoke-StockFlowApi POST '/api/goods-receipts' @{
                purchaseOrderId = $purchase.id; expectedOrderVersion = $purchase.version; idempotencyKey = [guid]::NewGuid();
                reason = 'Receive first synthetic laptop procurement lot.';
                lines = @(@{ purchaseOrderLineId = $purchaseLine.id; deliveredQuantity = '5'; acceptedQuantity = '4'; damagedQuantity = '1'; rejectedQuantity = '0' })
            } $inventoryToken | Out-Null
        }
        $purchase = Invoke-StockFlowApi GET "/api/purchase-orders/$($purchase.id)" $null $procurementToken
        $purchaseLine = $purchase.lines | Select-Object -First 1
        $receipts = Invoke-StockFlowApi GET ("/api/goods-receipts?warehouseId={0}&purchaseOrderId={1}&page=0&size=100" -f $warehouse.id,$purchase.id) $null $inventoryToken
        $received = Get-StockFlowAcceptedReceiptQuantity $receipts.content
        if ($received -lt 10) {
            $purchase = Invoke-StockFlowApi GET "/api/purchase-orders/$($purchase.id)" $null $procurementToken
            $purchaseLine = $purchase.lines | Select-Object -First 1
            $remaining = [decimal] $purchaseLine.outstandingQuantity
            if ($remaining -gt 0) {
                Invoke-StockFlowApi POST '/api/goods-receipts' @{
                    purchaseOrderId = $purchase.id; expectedOrderVersion = $purchase.version; idempotencyKey = [guid]::NewGuid();
                    reason = 'Complete remaining synthetic laptop procurement quantity.';
                    lines = @(@{ purchaseOrderLineId = $purchaseLine.id; deliveredQuantity = $remaining.ToString('0.######'); acceptedQuantity = $remaining.ToString('0.######'); damagedQuantity = '0'; rejectedQuantity = '0' })
                } $inventoryToken | Out-Null
            }
        }
    } elseif ($purchase.status -notin @('RECEIVED', 'REJECTED', 'CANCELLED')) { throw "Purchase order entered unsupported state $($purchase.status)." }
    $purchase = Invoke-StockFlowApi GET "/api/purchase-orders/$($purchase.id)" $null $procurementToken
    if ($purchase.status -ne 'RECEIVED') { throw "Expected completed partial-receipt purchase order; current status is $($purchase.status)." }

    $script:provisioningStage = 'sales order, reservation and dispatch'
    $customer = $customersByCode['DEMO-CUS-001']
    $salesReason = 'DEMO M8.1.01: Hyderabad laptop order with partial dispatch and active reservation.'
    $salesOrders = Invoke-StockFlowApi GET ("/api/sales-orders?warehouseId={0}&page=0&size=100" -f $warehouse.id) $null $salesToken
    $salesAuditEvents = [System.Collections.Generic.List[object]]::new()
    $salesAuditPageNumber = 0
    do {
        $salesAuditPage = Invoke-StockFlowApi GET "/api/audit?resourceType=SALES_ORDER&action=SALES_ORDER_CREATED&page=$salesAuditPageNumber&size=100" $null $token
        foreach ($event in $salesAuditPage.content) { $salesAuditEvents.Add($event) }
        $salesAuditPageNumber++
    } while ($salesAuditPageNumber -lt [int] $salesAuditPage.totalPages)
    $salesOrder = Get-StockFlowDemoSalesOrder $salesOrders.content $salesAuditEvents.ToArray() $salesReason `
        ([string] $customer.id) ([string] $warehouse.id) ([string] $product.id) 4
    if ($null -eq $salesOrder) {
        $salesOrder = Invoke-StockFlowApi POST '/api/sales-orders' @{
            customerId = $customer.id; warehouseId = $warehouse.id; idempotencyKey = [guid]::NewGuid(); reason = $salesReason;
            lines = @(@{ productId = $product.id; unitCode = 'PCS'; quantity = '4'; discountPercent = '0' })
        } $salesToken
    }
    if ($salesOrder.status -eq 'DRAFT') {
        $salesOrder = Invoke-StockFlowApi POST "/api/sales-orders/$($salesOrder.id)/submissions" @{ expectedVersion = $salesOrder.version; reason = 'Submit independent synthetic customer order.' } $salesToken
    }
    if ($salesOrder.status -eq 'PENDING_APPROVAL') {
        $salesOrder = Invoke-StockFlowApi POST "/api/sales-orders/$($salesOrder.id)/approval-decisions" @{ outcome = 'APPROVED'; expectedVersion = $salesOrder.version; reason = 'Independent Super Admin approval for synthetic sales order.' } $adminForApproval
    }
    if ($salesOrder.status -eq 'APPROVED') {
        $salesOrder = Invoke-StockFlowApi POST "/api/sales-orders/$($salesOrder.id)/payment-clearances" @{ externalReference = 'DEMO-RECEIPT-001'; reason = 'Synthetic manual payment clearance.' } $salesToken
    }
    if ($salesOrder.status -eq 'CONFIRMED') {
        $salesOrder = Invoke-StockFlowApi GET "/api/sales-orders/$($salesOrder.id)" $null $salesToken
        $salesLine = $salesOrder.lines | Select-Object -First 1
        if ([decimal] $salesLine.dispatchedQuantity -eq 0) {
            Invoke-StockFlowApi POST "/api/sales-orders/$($salesOrder.id)/dispatches" @{
                idempotencyKey = [guid]::NewGuid(); reason = 'Partially dispatch synthetic laptop order.';
                lines = @(@{ orderLineId = $salesLine.id; quantity = '2' })
            } $inventoryToken | Out-Null
        }
    }
    if ($salesOrder.status -notin @('PENDING_APPROVAL', 'APPROVED', 'CONFIRMED', 'PARTIALLY_DISPATCHED', 'DISPATCHED')) {
        throw "Sales order entered unsupported state $($salesOrder.status)."
    }
    $salesOrder = Invoke-StockFlowApi GET "/api/sales-orders/$($salesOrder.id)" $null $salesToken
    if ($salesOrder.status -ne 'PARTIALLY_DISPATCHED' -or [decimal] $salesOrder.lines[0].dispatchedQuantity -ne 2) {
        throw 'Sales scenario is not in the expected partially dispatched state.'
    }

    $script:provisioningStage = 'warehouse transfer and receipt'
    $destination = $warehouses['DEMO-WH-BLR']
    $transferReason = 'DEMO M8.1.01: Hyderabad to Bengaluru laptop replenishment in transit.'
    $transferPage = Invoke-StockFlowApi GET ("/api/warehouse-transfers?warehouseId={0}&page=0&size=100" -f $warehouse.id) $null $inventoryToken
    $transfer = @($transferPage.content | Where-Object { $_.reason -ceq $transferReason }) | Select-Object -First 1
    if ($null -eq $transfer) {
        $transfer = Invoke-StockFlowApi POST '/api/warehouse-transfers' @{
            idempotencyKey = [guid]::NewGuid(); sourceWarehouseId = $warehouse.id; destinationWarehouseId = $destination.id;
            lines = @(@{ productId = $product.id; quantity = '2' }); reason = $transferReason
        } $inventoryToken
    }
    if ($transfer.status -eq 'DRAFT') {
        $transfer = Invoke-StockFlowApi POST "/api/warehouse-transfers/$($transfer.id)/submission" @{ expectedVersion = $transfer.version; reason = 'Submit synthetic inter-warehouse replenishment.' } $inventoryToken
    }
    if ($transfer.status -eq 'PENDING_APPROVAL') {
        $transfer = Invoke-StockFlowApi POST "/api/warehouse-transfers/$($transfer.id)/approval-decisions" @{ outcome = 'APPROVED'; expectedVersion = $transfer.version; reason = 'Independent Super Admin transfer approval.' } $adminForApproval
    }
    if ($transfer.status -eq 'APPROVED') {
        $transferLine = $transfer.lines | Select-Object -First 1
        Invoke-StockFlowApi POST "/api/warehouse-transfers/$($transfer.id)/dispatches" @{
            idempotencyKey = [guid]::NewGuid(); reason = 'Dispatch synthetic replenishment into transit.';
            lines = @(@{ transferLineId = $transferLine.id; quantity = '2' })
        } $inventoryToken | Out-Null
    }
    $transfer = Invoke-StockFlowApi GET "/api/warehouse-transfers/$($transfer.id)" $null $inventoryToken
    if ($transfer.status -eq 'IN_TRANSIT') {
        $transferLine = $transfer.lines | Select-Object -First 1
        Invoke-StockFlowApi POST "/api/warehouse-transfers/$($transfer.id)/receipts" @{
            idempotencyKey = [guid]::NewGuid(); reason = 'Receive first synthetic replenishment unit at Bengaluru.';
            lines = @(@{ transferLineId = $transferLine.id; quantity = '1' })
        } $inventoryToken | Out-Null
    }
    $transfer = Invoke-StockFlowApi GET "/api/warehouse-transfers/$($transfer.id)" $null $inventoryToken
    if ($transfer.status -ne 'PARTIALLY_RECEIVED' -or [decimal] $transfer.lines[0].dispatchedQuantity -ne 2 -or [decimal] $transfer.lines[0].receivedQuantity -ne 1) {
        throw 'Transfer scenario is not in the expected partially received and in-transit state.'
    }

    $script:provisioningStage = 'stock adjustment scenarios'
    $hyderabadBalances = Invoke-StockFlowApi GET ("/api/inventory/balances?warehouseId={0}&page=0&size=100" -f $warehouse.id) $null $inventoryToken
    $laptopMapping = @($hyderabadBalances.content | Where-Object { $_.productId -eq $product.id }) | Select-Object -First 1
    if ($null -eq $laptopMapping) { throw 'Hyderabad laptop inventory balance is missing.' }
    $adjustments = Invoke-StockFlowApi GET ("/api/inventory/adjustments?warehouseId={0}&page=0&size=100" -f $warehouse.id) $null $inventoryToken
    $adjustment = @($adjustments.content | Where-Object { $_.mappingId -eq $laptopMapping.mappingId -and $_.reason -eq 'DEMO M8.1.01: classify one laptop as damaged.' }) | Select-Object -First 1
    if ($null -eq $adjustment) {
        $adjustment = Invoke-StockFlowApi POST '/api/inventory/adjustments' @{
            idempotencyKey = [guid]::NewGuid(); mappingId = $laptopMapping.mappingId; warehouseId = $warehouse.id;
            expectedBalanceVersion = $laptopMapping.balanceVersion; sellableDelta = '-1'; damagedDelta = '1'; quarantinedDelta = '0';
            unitCost = $null; reason = 'DEMO M8.1.01: classify one laptop as damaged.'
        } $inventoryToken
    }
    if ($adjustment.status -eq 'PENDING') {
        Invoke-StockFlowApi POST "/api/inventory/adjustments/$($adjustment.id)/approval-decisions" @{
            outcome = 'APPROVED'; expectedVersion = $adjustment.version; reason = 'Independent approval of synthetic damaged-stock reclassification.'
        } $adminForApproval | Out-Null
    }
    $adjustment = Invoke-StockFlowApi GET "/api/inventory/adjustments/$($adjustment.id)" $null $inventoryToken
    if ($adjustment.status -ne 'APPROVED') { throw 'Damaged-stock reclassification was not independently approved.' }
    $hyderabadBalances = Invoke-StockFlowApi GET ("/api/inventory/balances?warehouseId={0}&page=0&size=100" -f $warehouse.id) $null $inventoryToken
    $laptopMapping = @($hyderabadBalances.content | Where-Object { $_.productId -eq $product.id }) | Select-Object -First 1
    $positiveReason = 'DEMO M8.1.01: approved positive laptop count adjustment.'
    $adjustments = Invoke-StockFlowApi GET ("/api/inventory/adjustments?warehouseId={0}&page=0&size=100" -f $warehouse.id) $null $inventoryToken
    $positiveAdjustment = @($adjustments.content | Where-Object { $_.mappingId -eq $laptopMapping.mappingId -and $_.reason -eq $positiveReason }) | Select-Object -First 1
    if ($null -eq $positiveAdjustment) {
        $positiveAdjustment = Invoke-StockFlowApi POST '/api/inventory/adjustments' @{
            idempotencyKey = [guid]::NewGuid(); mappingId = $laptopMapping.mappingId; warehouseId = $warehouse.id;
            expectedBalanceVersion = $laptopMapping.balanceVersion; sellableDelta = '1'; damagedDelta = '0'; quarantinedDelta = '0';
            unitCost = '42000'; reason = $positiveReason
        } $inventoryToken
    }
    if ($positiveAdjustment.status -eq 'PENDING') {
        Invoke-StockFlowApi POST "/api/inventory/adjustments/$($positiveAdjustment.id)/approval-decisions" @{
            outcome = 'APPROVED'; expectedVersion = $positiveAdjustment.version; reason = 'Independent approval of synthetic positive stock count adjustment.'
        } $adminForApproval | Out-Null
    }
    $positiveAdjustment = Invoke-StockFlowApi GET "/api/inventory/adjustments/$($positiveAdjustment.id)" $null $inventoryToken
    if ($positiveAdjustment.status -ne 'APPROVED') { throw 'Positive stock adjustment was not independently approved.' }

    $chennai = $warehouses['DEMO-WH-MAA']
    $chennaiBalances = Invoke-StockFlowApi GET ("/api/inventory/balances?warehouseId={0}&page=0&size=100" -f $chennai.id) $null $inventoryToken
    $outOfStock = @($chennaiBalances.content | Where-Object { $_.productId -eq $productsBySku['DEMO-ACC-001'].id }) | Select-Object -First 1
    if ($null -ne $outOfStock -and [decimal] $outOfStock.sellableQuantity -eq 0) {
        $pendingAdjustments = Invoke-StockFlowApi GET ("/api/inventory/adjustments?warehouseId={0}&status=PENDING&page=0&size=100" -f $chennai.id) $null $inventoryToken
        if (-not @($pendingAdjustments.content | Where-Object { $_.mappingId -eq $outOfStock.mappingId }).Count) {
            Invoke-StockFlowApi POST '/api/inventory/adjustments' @{
                idempotencyKey = [guid]::NewGuid(); mappingId = $outOfStock.mappingId; warehouseId = $chennai.id;
                expectedBalanceVersion = $outOfStock.balanceVersion; sellableDelta = '0'; damagedDelta = '1'; quarantinedDelta = '0';
                unitCost = '850'; reason = 'DEMO M8.1.01: pending quality review for damaged accessory.'
            } $inventoryToken | Out-Null
        }
    }

    $script:provisioningStage = 'dashboard, alerts, reports and audit verification'
    $dashboard = Invoke-StockFlowApi GET '/api/dashboard' $null
    $allAlerts = Get-StockFlowPageItems '/api/alerts' 'content' 'totalElements'
    $reportCounts = @{}
    foreach ($reportName in @('inventory-stock','inventory-valuation','low-stock','stock-movements','purchases','sales','warehouse-transfers','stock-adjustments')) {
        $report = Invoke-StockFlowApi GET ("/api/reports/{0}?warehouseId={1}&page=0&size=100" -f $reportName,$warehouse.id) $null
        $reportCounts[$reportName] = $report.totalElements
    }
    $audit = Invoke-StockFlowApi GET '/api/audit?resourceType=STOCK_ADJUSTMENT&page=0&size=100' $null
    if ($null -eq $dashboard -or $null -eq $allAlerts -or $reportCounts.Count -ne 8 -or $null -eq $audit) {
        throw 'Dashboard, alert, report, or audit verification did not return authoritative API data.'
    }
    if ($dashboard.lowStockProducts -lt 1 -or $dashboard.outOfStockProducts -lt 1 -or $dashboard.pendingApprovals -lt 1) {
        throw 'Expected low-stock, out-of-stock, and pending-approval dashboard scenarios are absent.'
    }
    if (-not @($allAlerts | Where-Object { $_.type -eq 'LOW_STOCK' }).Count -or
        -not @($allAlerts | Where-Object { $_.type -eq 'OUT_OF_STOCK' }).Count) {
        throw 'Expected low-stock and out-of-stock alerts are absent.'
    }
    foreach ($reportName in @('inventory-stock','inventory-valuation','low-stock','stock-movements','purchases','sales','warehouse-transfers','stock-adjustments')) {
        if ($reportCounts[$reportName] -lt 1) { throw "Expected meaningful $reportName report data is absent." }
    }
    $inventoryCount = 0
    foreach ($warehouseSpec in $manifest.warehouses) {
        $warehouse = $warehouses[$warehouseSpec.code]
        $balances = Get-StockFlowPageItems ("/api/inventory/balances?warehouseId={0}" -f $warehouse.id) 'content' 'totalElements'
        $inventoryCount += $balances.Count
        foreach ($balance in $balances) {
            $sellable = [decimal] $balance.sellableQuantity
            $damaged = [decimal] $balance.damagedQuantity
            $quarantined = [decimal] $balance.quarantinedQuantity
            $physical = [decimal] $balance.physicalQuantity
            $available = [decimal] $balance.availableQuantity
            if ($sellable -lt 0 -or $damaged -lt 0 -or $quarantined -lt 0 -or $physical -ne ($sellable + $damaged + $quarantined)) {
                throw "Inventory quantity ledger is inconsistent for mapping $($balance.mappingId)."
            }
            if ($available -lt 0 -or $available -gt $sellable) { throw "Available quantity is inconsistent for mapping $($balance.mappingId)." }
            if ($balance.valuationStatus -eq 'VALUED' -and $null -eq $balance.carryingValue) { throw "Valued mapping $($balance.mappingId) has no carrying value." }
        }
    }
    if ($inventoryCount -lt ($manifest.warehouses.Count * $manifest.products.Count)) { throw 'Not all product-warehouse inventory balances were verified.' }

    Write-Output 'Provisioned and verified catalogue, warehouses, synthetic roles, suppliers, customers, offers, mappings, thresholds, approved opening stock, procurement receipts, sales reservations and partial dispatch, an independently approved partially received transfer with remaining in-transit quantity, approved positive and damaged-stock adjustments, a pending quality adjustment, inventory ledger quantities and valuation, dashboard, alerts, all eight reports, and audit data.'
    Write-Output ("Report row counts: {0}" -f (($reportCounts.GetEnumerator() | Sort-Object Name | ForEach-Object { "$($_.Name)=$($_.Value)" }) -join ', '))
}
finally {
    $token = $null
    $headers = $null
    $script:stockFlowWebSession = $null
    $script:tokenRoleByValue = $null
    $script:currentProvisioningTokens = $null
    $procurementToken = $null; $salesToken = $null; $inventoryToken = $null
    $script:roleLoginEmails = $null
}
