[CmdletBinding()]
param(
    [string]$MySqlClient = 'C:\Program Files\MySQL\MySQL Server 8.4\bin\mysql.exe'
)

$ErrorActionPreference = 'Stop'
$backendDirectory = Split-Path -Parent $PSScriptRoot
$environmentFile = Join-Path $backendDirectory '.env.verify'
$expectedVersion = '8.4.13'
$schema = 'stockflow_verify'
$runtimeUser = 'stockflow_verify_runtime'
$migrationUser = 'stockflow_verify_migrator'

if (-not (Test-Path -LiteralPath $MySqlClient -PathType Leaf)) {
    throw "MySQL client not found at '$MySqlClient'. Pass -MySqlClient with the MySQL 8.4 mysql.exe path."
}
if (Test-Path -LiteralPath $environmentFile) {
    throw "'$environmentFile' already exists. It was left unchanged; inspect the existing verification setup before proceeding."
}

function New-LocalSecret {
    $bytes = [byte[]]::new(48)
    $generator = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $generator.GetBytes($bytes) } finally { $generator.Dispose() }
    [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
}

$preflightSql = @"
SELECT CONCAT(VERSION(), '|', @@port, '|',
    (SELECT COUNT(*) FROM information_schema.schemata WHERE LOWER(schema_name)=LOWER('$schema')), '|',
    (SELECT COUNT(*) FROM mysql.user WHERE LOWER(user)=LOWER('$runtimeUser')), '|',
    (SELECT COUNT(*) FROM mysql.user WHERE LOWER(user)=LOWER('$migrationUser')));
"@

Write-Host 'Enter the MySQL administrator password when prompted. It is used by the client only and is never written to disk.'
$preflight = (& $MySqlClient --protocol=TCP --host=127.0.0.1 --port=3306 --user=root --password --batch --skip-column-names --execute $preflightSql) -join ''
if ($LASTEXITCODE -ne 0) {
    throw 'Could not authenticate or inspect the local MySQL server. No database changes were made.'
}
$expectedPreflight = '^' + [regex]::Escape($expectedVersion) + '\|3306\|0\|0\|0$'
if ($preflight -notmatch $expectedPreflight) {
    throw "Refusing provisioning: expected MySQL $expectedVersion on 127.0.0.1:3306 with no existing '$schema' schema or dedicated accounts."
}

$runtimePassword = New-LocalSecret
$migrationPassword = New-LocalSecret
$environmentContents = @(
    'DB_VERIFY_URL=jdbc:mysql://127.0.0.1:3306/stockflow_verify?useUnicode=true&characterEncoding=utf8&serverTimezone=UTC'
    "DB_VERIFY_RUNTIME_USERNAME=$runtimeUser"
    "DB_VERIFY_RUNTIME_PASSWORD=$runtimePassword"
    "DB_VERIFY_MIGRATION_USERNAME=$migrationUser"
    "DB_VERIFY_MIGRATION_PASSWORD=$migrationPassword"
) -join "`n"

try {
    [System.IO.File]::WriteAllText($environmentFile, $environmentContents + "`n", [System.Text.UTF8Encoding]::new($false))
    $acl = Get-Acl -LiteralPath $environmentFile
    $acl.SetAccessRuleProtection($true, $false)
    $owner = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
    $rule = [System.Security.AccessControl.FileSystemAccessRule]::new($owner, 'FullControl', 'Allow')
    $acl.SetAccessRule($rule)
    Set-Acl -LiteralPath $environmentFile -AclObject $acl
} catch {
    Remove-Item -LiteralPath $environmentFile -Force -ErrorAction SilentlyContinue
    throw 'Could not create the owner-restricted local verification credential file. No database changes were made.'
}

$sql = @"
CREATE DATABASE $schema CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER '$runtimeUser'@'127.0.0.1' IDENTIFIED BY '$runtimePassword';
GRANT SELECT, INSERT, UPDATE, DELETE ON $schema.* TO '$runtimeUser'@'127.0.0.1';
CREATE USER '$migrationUser'@'127.0.0.1' IDENTIFIED BY '$migrationPassword';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
    ON $schema.* TO '$migrationUser'@'127.0.0.1';
"@

Write-Host 'Enter the MySQL administrator password again when prompted to create the isolated verification schema and accounts.'
$sql | & $MySqlClient --protocol=TCP --host=127.0.0.1 --port=3306 --user=root --password --batch --show-warnings
if ($LASTEXITCODE -ne 0) {
    throw "MySQL provisioning reported an error. The secure credential file remains at '$environmentFile' because some DDL may already have succeeded. Inspect the server state before any retry; this script never drops the schema or accounts."
}

Write-Host "Provisioned '$schema' on 127.0.0.1:3306."
Write-Host "Runtime account '$runtimeUser': SELECT, INSERT, UPDATE, DELETE on '$schema' only."
Write-Host "Migration account '$migrationUser': SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES on '$schema' only."
Write-Host "Verification credentials are in '$environmentFile' with an owner-only ACL; no passwords were printed or saved for the administrator."
