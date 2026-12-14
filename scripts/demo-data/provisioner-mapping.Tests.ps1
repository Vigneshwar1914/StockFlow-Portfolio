$script:provisionerPath = Join-Path $PSScriptRoot 'Provision-DemoCatalogue.ps1'
$script:provisionerSource = Get-Content -Raw -LiteralPath $script:provisionerPath
$script:tokens = $null
$script:parseErrors = $null
$script:provisionerAst = [System.Management.Automation.Language.Parser]::ParseFile(
    $script:provisionerPath, [ref]$script:tokens, [ref]$script:parseErrors)
$script:mappingActionAst = $script:provisionerAst.FindAll({
    param($node)
    $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
        $node.Name -eq 'Get-StockFlowDemoMappingAction'
}, $true) | Select-Object -First 1
$script:thresholdMatchAst = $script:provisionerAst.FindAll({
    param($node)
    $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
        $node.Name -eq 'Test-StockFlowDemoMappingThresholdsMatch'
}, $true) | Select-Object -First 1
$script:acceptedReceiptQuantityAst = $script:provisionerAst.FindAll({
    param($node)
    $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
        $node.Name -eq 'Get-StockFlowAcceptedReceiptQuantity'
}, $true) | Select-Object -First 1
$script:openingStockActionAst = $script:provisionerAst.FindAll({
    param($node)
    $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
        $node.Name -eq 'Get-StockFlowOpeningStockAction'
}, $true) | Select-Object -First 1
$script:salesOrderResumeAst = $script:provisionerAst.FindAll({
    param($node)
    $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
        $node.Name -eq 'Get-StockFlowDemoSalesOrder'
}, $true) | Select-Object -First 1

Describe 'StockFlow demonstration mapping resume safety' {
    It 'permits enabling only an untouched mapping created by this provisioner' {
        $script:parseErrors.Count | Should Be 0
        $script:mappingActionAst | Should Not Be $null
        . ([scriptblock]::Create($script:mappingActionAst.Extent.Text))
        $reason = 'Create synthetic demonstration product warehouse mapping.'

        (Get-StockFlowDemoMappingAction ([pscustomobject]@{
            lifecycleStatus = 'RESTRICTED'; lifecycleReason = $reason; version = 0
        }) $reason) | Should Be 'ENABLE'
        (Get-StockFlowDemoMappingAction ([pscustomobject]@{
            lifecycleStatus = 'ENABLED'; lifecycleReason = 'operator enabled'; version = 3
        }) $reason) | Should Be 'KEEP_ENABLED'

        $message = $null
        try {
            Get-StockFlowDemoMappingAction ([pscustomobject]@{
                lifecycleStatus = 'RESTRICTED'; lifecycleReason = 'Safety restriction'; version = 2
            }) $reason | Out-Null
        } catch { $message = $_.Exception.Message }
        $message | Should Match 'no automatic override'

        $message = $null
        try {
            Get-StockFlowDemoMappingAction ([pscustomobject]@{
                lifecycleStatus = 'RESTRICTED'; lifecycleReason = $reason; version = 1
            }) $reason | Out-Null
        } catch { $message = $_.Exception.Message }
        $message | Should Match 'no automatic override'

        $message = $null
        try {
            Get-StockFlowDemoMappingAction ([pscustomobject]@{
                lifecycleStatus = 'DISABLED'; lifecycleReason = $reason; version = 0
            }) $reason | Out-Null
        } catch { $message = $_.Exception.Message }
        $message | Should Match 'disabled mappings'
    }

    It 'compares both expected thresholds by decimal value rather than formatted scale' {
        $script:thresholdMatchAst | Should Not Be $null
        . ([scriptblock]::Create($script:thresholdMatchAst.Extent.Text))

        (Test-StockFlowDemoMappingThresholdsMatch ([pscustomobject]@{
            lowStockThreshold = '4.000000'; reorderThreshold = '7.000000'
        }) '4' '7') | Should Be $true
        (Test-StockFlowDemoMappingThresholdsMatch ([pscustomobject]@{
            lowStockThreshold = '4.000000'; reorderThreshold = '8.000000'
        }) '4' '7') | Should Be $false
        (Test-StockFlowDemoMappingThresholdsMatch ([pscustomobject]@{
            lowStockThreshold = $null; reorderThreshold = $null
        }) $null $null) | Should Be $true
        (Test-StockFlowDemoMappingThresholdsMatch ([pscustomobject]@{
            lowStockThreshold = '1.000000'; reorderThreshold = '2.000000'
        }) $null $null) | Should Be $false
    }

    It 'uses the populated alerts collection in final verification' {
        [regex]::IsMatch($script:provisionerSource, '\$null\s+-eq\s+\$allAlerts') | Should Be $true
        [regex]::IsMatch($script:provisionerSource, '\$null\s+-eq\s+\$alerts\b') | Should Be $false
    }

    It 'resumes the sales order through its audit marker because the order response omits reason' {
        $script:salesOrderResumeAst | Should Not Be $null
        [regex]::IsMatch($script:provisionerSource, 'resourceType=SALES_ORDER&action=SALES_ORDER_CREATED') | Should Be $true
        [regex]::IsMatch($script:provisionerSource, '\$salesOrders\.content\s*\|\s*Where-Object\s*\{\s*\$_.reason') | Should Be $false

        Set-StrictMode -Version Latest
        . ([scriptblock]::Create($script:salesOrderResumeAst.Extent.Text))
        $order = [pscustomobject]@{ id = 'order-1'; customerId = 'customer-1'; warehouseId = 'warehouse-1'; lines = @(
            [pscustomobject]@{ productId = 'product-1'; quantity = '4' }
        ) }
        $event = [pscustomobject]@{ resourceType = 'SALES_ORDER'; action = 'SALES_ORDER_CREATED'; resourceId = 'order-1'; reason = 'Demo sales marker.' }
        (Get-StockFlowDemoSalesOrder @($order) @($event) 'Demo sales marker.' 'customer-1' 'warehouse-1' 'product-1' 4).id | Should Be 'order-1'
        (Get-StockFlowDemoSalesOrder @($order) @() 'Demo sales marker.' 'customer-1' 'warehouse-1' 'product-1' 4) | Should Be $null

        $conflictingEvent = [pscustomobject]@{ resourceType = 'SALES_ORDER'; action = 'SALES_ORDER_CREATED'; resourceId = 'order-1'; reason = 'Demo sales marker.' }
        $message = $null
        try { Get-StockFlowDemoSalesOrder @([pscustomobject]@{ id = 'order-1'; customerId = 'other'; warehouseId = 'warehouse-1'; lines = @() }) @($conflictingEvent) 'Demo sales marker.' 'customer-1' 'warehouse-1' 'product-1' 4 | Out-Null }
        catch { $message = $_.Exception.Message }
        $message | Should Match 'conflicts with the demonstration request'
        Remove-Item Function:\Get-StockFlowDemoSalesOrder -ErrorAction SilentlyContinue
    }

    It 'sums receipt quantities under StrictMode when receipts or lines are empty' {
        $script:acceptedReceiptQuantityAst | Should Not Be $null
        Set-StrictMode -Version Latest
        . ([scriptblock]::Create($script:acceptedReceiptQuantityAst.Extent.Text))

        (Get-StockFlowAcceptedReceiptQuantity @()) | Should Be ([decimal] 0)
        $receipts = @(
            [pscustomobject]@{ lines = @([pscustomobject]@{ acceptedQuantity = '4' }, [pscustomobject]@{ acceptedQuantity = '1.5' }) },
            [pscustomobject]@{ lines = @() }
        )
        (Get-StockFlowAcceptedReceiptQuantity $receipts) | Should Be ([decimal] 5.5)
        Remove-Item Function:\Get-StockFlowAcceptedReceiptQuantity -ErrorAction SilentlyContinue
    }

    It 'posts the remainder after the first partial goods receipt in the same provisioning run' {
        $purchaseReceiptFlow = [regex]::Match($script:provisionerSource,
            '(?s)if \(\$received -eq 0\) \{.*?\n\s*\}\s*\$purchase = Invoke-StockFlowApi GET.*?\$received = Get-StockFlowAcceptedReceiptQuantity \$receipts\.content\s*if \(\$received -lt 10\)')
        $purchaseReceiptFlow.Success | Should Be $true
        $script:provisionerSource | Should Not Match 'elseif \(\$received -lt 10\)'
    }

    It 'recognizes a verified opening entry after later receipts change physical stock' {
        $script:openingStockActionAst | Should Not Be $null
        Set-StrictMode -Version Latest
        . ([scriptblock]::Create($script:openingStockActionAst.Extent.Text))
        $entry = [pscustomobject]@{
            mappingId = 'mapping-1'; warehouseId = 'warehouse-1'; status = 'APPROVED'; quantity = '12.000000'
            reason = 'Post synthetic demonstration opening inventory.'
        }
        (Get-StockFlowOpeningStockAction @($entry) 'mapping-1' 'warehouse-1' 12 17) | Should Be 'RESUME'
        (Get-StockFlowOpeningStockAction @() 'mapping-1' 'warehouse-1' 12 0) | Should Be 'CREATE'
        $message = $null
        try { Get-StockFlowOpeningStockAction @() 'mapping-1' 'warehouse-1' 12 5 | Out-Null }
        catch { $message = $_.Exception.Message }
        $message | Should Match 'no matching opening-stock entry'
        Remove-Item Function:\Get-StockFlowOpeningStockAction -ErrorAction SilentlyContinue
    }

    It 'appends pagination with an ampersand when the path already has filters under StrictMode' {
        $pageFunctionAst = $script:provisionerAst.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and
                $node.Name -eq 'Get-StockFlowPageItems'
        }, $true) | Select-Object -First 1
        $pageFunctionAst | Should Not Be $null
        Set-StrictMode -Version Latest
        $script:capturedPagePaths = [System.Collections.Generic.List[string]]::new()
        function Invoke-StockFlowApi {
            param([string] $Method, [string] $Path, [object] $Body)
            $script:capturedPagePaths.Add($Path)
            return [pscustomobject]@{ content = @(); totalElements = 0 }
        }
        . ([scriptblock]::Create($pageFunctionAst.Extent.Text))

        $items = @(Get-StockFlowPageItems '/api/product-warehouse-mappings?warehouseId=warehouse-id' 'content' 'totalElements')

        $script:capturedPagePaths.Count | Should Be 1
        $script:capturedPagePaths[0] | Should Be '/api/product-warehouse-mappings?warehouseId=warehouse-id&page=0&size=100'
        $items.Count | Should Be 0
        Remove-Item Function:\Invoke-StockFlowApi -ErrorAction SilentlyContinue
        Remove-Item Function:\Get-StockFlowPageItems -ErrorAction SilentlyContinue
        Remove-Variable capturedPagePaths -Scope Script -ErrorAction SilentlyContinue
    }
}
