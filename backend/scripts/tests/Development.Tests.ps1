$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\..\Development-Guard.ps1"

function Assert-Rejected([scriptblock]$Check) {
    try { & $Check } catch {
        if ($_.Exception.Message -like 'Refusing development*') { return }
        throw
    }
    throw 'Unsafe input accepted.'
}

$target = 'jdbc:mysql://127.0.0.1:3306/stockflow_local'
Assert-DevelopmentTarget $target
foreach ($invalid in @('', 'stockflow_test', 'stockflow_verify', 'stockflow_prod', 'stockflow_local2', 'STOCKFLOW_LOCAL')) {
    Assert-Rejected { Assert-DevelopmentTarget "jdbc:mysql://127.0.0.1:3306/$invalid" }
}
foreach ($invalid in @("${target}?user=root", "$target/other", "$target ", "jdbc:mysql://localhost:3306/stockflow_local",
    'jdbc:mysql://127.0.0.1:3307/stockflow_local', 'jdbc:mysql://192.0.2.1:3306/stockflow_local')) {
    Assert-Rejected { Assert-DevelopmentTarget $invalid }
}
Assert-EmptyDevelopmentServer '8.4.13|3306|0|0|0'
foreach ($invalid in @('8.4.13|3306|0|1|0', '8.4.13|3306|0|0|1', '8.4.13|3306|1|0|0',
    '8.0.1|3306|0|0|0', '8.4.13|3307|0|0|0', '')) {
    Assert-Rejected { Assert-EmptyDevelopmentServer $invalid }
}
Assert-Rejected { & "$PSScriptRoot\..\Start-IndependentDevelopment.ps1" Check -DatabaseUrl 'jdbc:mysql://127.0.0.1:3306/stockflow_verify' }
$original = $env:SPRING_FLYWAY_URL
try {
    $env:SPRING_FLYWAY_URL = 'jdbc:mysql://192.0.2.1:3306/other'
    Assert-Rejected { Assert-DevelopmentEnvironment }
} finally {
    $env:SPRING_FLYWAY_URL = $original
}
Write-Output 'Development target and provisioning guards passed (2 valid, 20 rejected). No database connections.'
