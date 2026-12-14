function ConvertFrom-GrantIdentifier([string]$Value) {
    $identifier = $Value.Trim()
    if ($identifier.Length -ge 2) {
        $quote = $identifier.Substring(0, 1)
        if (($quote -eq '`' -or $quote -eq "'" -or $quote -eq '"') -and
                $identifier.Substring($identifier.Length - 1, 1) -eq $quote) {
            $identifier = $identifier.Substring(1, $identifier.Length - 2)
            $identifier = $identifier.Replace($quote + $quote, $quote)
        }
    }
    return $identifier
}

function Test-VerificationAccountGrants {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)] [AllowEmptyCollection()] [string[]]$GrantLines,
        [Parameter(Mandatory)] [string]$Account,
        [Parameter(Mandatory)] [string]$AccountHost,
        [Parameter(Mandatory)] [string]$Schema,
        [Parameter(Mandatory)] [string[]]$SchemaPrivileges
    )

    if ($GrantLines.Count -ne 2) { return $false }

    $usageCount = 0
    $schemaGrantCount = 0
    $expectedPrivilegeKey = (@($SchemaPrivileges | ForEach-Object { $_.Trim().ToUpperInvariant() } | Sort-Object) -join ',')

    foreach ($line in $GrantLines) {
        if ([string]::IsNullOrWhiteSpace($line) -or $line -match '(?i)\bWITH\s+GRANT\s+OPTION\b') { return $false }

        $grantMatch = [regex]::Match($line.Trim(), '^GRANT\s+(?<privileges>.+?)\s+ON\s+(?<scope>.+?)\s+TO\s+(?<target>.+?)\s*;?\s*$', [System.Text.RegularExpressions.RegexOptions]::IgnoreCase)
        if (-not $grantMatch.Success) { return $false }

        $targetMatch = [regex]::Match($grantMatch.Groups['target'].Value, '^\s*(?<user>.+?)\s*@\s*(?<host>.+?)\s*$')
        if (-not $targetMatch.Success) { return $false }
        $actualAccount = ConvertFrom-GrantIdentifier $targetMatch.Groups['user'].Value
        $actualHost = ConvertFrom-GrantIdentifier $targetMatch.Groups['host'].Value
        if (-not $actualAccount.Equals($Account, [StringComparison]::OrdinalIgnoreCase) -or
                -not $actualHost.Equals($AccountHost, [StringComparison]::OrdinalIgnoreCase)) { return $false }

        $scope = $grantMatch.Groups['scope'].Value.Trim()
        $privilegeKey = (@($grantMatch.Groups['privileges'].Value -split ',' | ForEach-Object { $_.Trim().ToUpperInvariant() } | Sort-Object) -join ',')
        if ($scope -eq '*.*') {
            if ($privilegeKey -cne 'USAGE') { return $false }
            $usageCount++
            continue
        }

        $schemaMatch = [regex]::Match($scope, '^(?<identifier>.+?)\s*\.\s*\*\s*$')
        if (-not $schemaMatch.Success) { return $false }
        $actualSchema = ConvertFrom-GrantIdentifier $schemaMatch.Groups['identifier'].Value
        if (-not $actualSchema.Equals($Schema, [StringComparison]::OrdinalIgnoreCase) -or
                $privilegeKey -cne $expectedPrivilegeKey) { return $false }
        $schemaGrantCount++
    }

    return ($usageCount -eq 1 -and $schemaGrantCount -eq 1)
}
