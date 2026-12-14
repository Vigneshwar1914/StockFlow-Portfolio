function Assert-DevelopmentTarget([string]$Url) {
    if (![string]::Equals($Url, 'jdbc:mysql://127.0.0.1:3306/stockflow_local', [StringComparison]::Ordinal)) {
        throw 'Refusing development target. Only native stockflow_local on 127.0.0.1:3306 is allowed.'
    }
}

function Assert-EmptyDevelopmentServer([string]$Result) {
    if ($Result -cnotmatch '\A8\.4\.[0-9]+\|3306\|0\|0\|0\z') {
        throw 'Refusing development provisioning. Expected MySQL 8.4 on 3306 with no local schema or development accounts.'
    }
}

function Assert-DevelopmentEnvironment {
    foreach ($entry in Get-ChildItem Env:) {
        if ($entry.Name -match '^(DB_|SPRING_|SERVER_|STOCKFLOW_|SMTP_|MYSQL_|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$|NODE_OPTIONS$|NODE_TLS_REJECT_UNAUTHORIZED$)') {
            throw "Refusing development overrides. Clear $($entry.Name) from this process."
        }
    }
}

function Assert-PrivateDevelopmentPath([string]$Path) {
    $item = Get-Item -Force -LiteralPath $Path
    $acl = Get-Acl -LiteralPath $Path
    $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User
    if (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
        $acl.GetOwner([Security.Principal.SecurityIdentifier]) -ne $sid) {
        throw 'Refusing development path with unexpected ownership or a reparse point.'
    }
    foreach ($rule in $acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])) {
        if ($rule.IdentityReference -ne $sid -and $rule.AccessControlType -eq 'Allow') {
            throw 'Refusing development path accessible to another identity.'
        }
    }
}
