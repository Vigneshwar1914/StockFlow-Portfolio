# Run in a dedicated Windows PowerShell process. No settings persist in the caller.
[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('Keys','Renew','Check','Provision','Backend','Bootstrap','Frontend')]
    [string]$Action,
    [string]$DatabaseUrl = 'jdbc:mysql://127.0.0.1:3306/stockflow_local'
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\Development-Guard.ps1"
Assert-DevelopmentTarget $DatabaseUrl
Assert-DevelopmentEnvironment

$backend = Split-Path -Parent $PSScriptRoot
$frontend = Join-Path (Split-Path -Parent $backend) 'frontend'
$private = Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'StockFlow-Independent'
$mysql = 'C:\Program Files\MySQL\MySQL Server 8.4\bin\mysql.exe'
$jar = Join-Path $backend 'target\stockflow-backend-0.1.0-SNAPSHOT.jar'
if (Test-Path -LiteralPath "$backend\.env") { throw 'Use a fresh checkout without backend/.env.' }

function New-DevelopmentSecret {
    $bytes = [byte[]]::new(36)
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return 'aA9!' + [Convert]::ToBase64String($bytes)
}

function Protect-Secret([string]$Value) {
    ConvertTo-SecureString -String $Value -AsPlainText -Force
}

function Read-Secret([Security.SecureString]$Value) {
    [Net.NetworkCredential]::new('', $Value).Password
}

function Assert-LoopbackPort([int]$Port, [bool]$Expected) {
    $listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
    $open = @($listeners | Where-Object Port -eq $Port)
    if (!$Expected -and $open.Count) { throw "Port $Port must be free." }
    if ($Expected -and '127.0.0.1' -notin $open.Address.IPAddressToString) {
        throw "Expected a listener on 127.0.0.1:$Port."
    }
}

function Initialize-DevelopmentDatabase {
    if (Test-Path "$private\database.xml") { throw 'Database configuration already exists.' }
    if ((& $mysql --no-defaults --no-login-paths --version) -notmatch 'Ver 8\.4\.') {
        throw 'Expected native MySQL 8.4 client.'
    }
    $options = @('--no-defaults','--no-login-paths','--protocol=TCP','--host=127.0.0.1','--port=3306',
        '--user=root','--password','--batch','--skip-column-names')
    $inspect = @"
SELECT CONCAT(VERSION(), '|', @@port, '|', @@global.partial_revokes, '|',
 (SELECT COUNT(*) FROM information_schema.schemata WHERE LOWER(schema_name)='stockflow_local'), '|',
 (SELECT COUNT(*) FROM mysql.user WHERE LOWER(user) IN ('sf_dev_runtime','sf_dev_migrator')));
"@
    $result = & $mysql @options --execute $inspect
    if ($LASTEXITCODE) { throw 'Local MySQL inspection failed.' }
    Assert-EmptyDevelopmentServer ($result -join '')
    $runtime = New-DevelopmentSecret
    $migrator = New-DevelopmentSecret
    # Keep recovery material if MySQL commits only part of the DDL.
    @{ Runtime = Protect-Secret $runtime; Migrator = Protect-Secret $migrator; Url = $DatabaseUrl } |
        Export-Clixml -LiteralPath "$private\database.xml" -NoClobber
    $ddl = @"
CREATE DATABASE stockflow_local CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER 'sf_dev_runtime'@'127.0.0.1' IDENTIFIED BY '$runtime';
CREATE USER 'sf_dev_migrator'@'127.0.0.1' IDENTIFIED BY '$migrator';
GRANT SELECT, INSERT, UPDATE, DELETE ON ``stockflow\_local``.* TO 'sf_dev_runtime'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES ON ``stockflow\_local``.* TO 'sf_dev_migrator'@'127.0.0.1';
"@
    $ddl | & $mysql @options 2>$null
    if ($LASTEXITCODE) { throw 'Provisioning incomplete. Preserve database.xml and inspect local state before recovery.' }
    New-Item -Path "$private\provisioned" -ItemType File | Out-Null
}

function Start-DevelopmentBackend {
    $config = Import-Clixml -LiteralPath "$private\database.xml"
    Assert-DevelopmentTarget $config.Url
    if (!(Test-Path "$private\provisioned") -or !(Test-Path $jar)) {
        throw 'Provisioning must be complete and the reviewed JAR must exist.'
    }
    if ($Action -eq 'Bootstrap') {
        if ((Read-Host 'After operator approval, type BOOTSTRAP stockflow_local') -cne 'BOOTSTRAP stockflow_local') {
            throw 'Bootstrap cancelled.'
        }
    } else {
        Assert-LoopbackPort 1025 $true
    }
    Assert-LoopbackPort 8443 $false
    $env:DB_URL = $DatabaseUrl + '?useUnicode=true&characterEncoding=utf8&serverTimezone=UTC'
    $env:DB_RUNTIME_USERNAME = 'sf_dev_runtime'
    $env:DB_RUNTIME_PASSWORD = Read-Secret $config.Runtime
    $env:DB_MIGRATION_USERNAME = 'sf_dev_migrator'
    $env:DB_MIGRATION_PASSWORD = Read-Secret $config.Migrator
    $env:SPRING_CONFIG_LOCATION = 'classpath:/application.yml'
    $env:SERVER_ADDRESS = '127.0.0.1'
    $env:SERVER_PORT = '8443'
    $env:SERVER_SSL_ENABLED = 'true'
    $env:SERVER_SSL_KEY_STORE = ([uri]$pfx).AbsoluteUri
    $env:SERVER_SSL_KEY_STORE_TYPE = 'PKCS12'
    $env:SERVER_SSL_KEY_STORE_PASSWORD = $password
    $env:STOCKFLOW_JWT_ENABLED = 'true'
    $env:STOCKFLOW_JWT_PRIVATE_KEY_LOCATION = ([uri]"$private\jwt-private.pem").AbsoluteUri
    $env:STOCKFLOW_JWT_PUBLIC_KEY_LOCATION = ([uri]"$private\jwt-public.pem").AbsoluteUri
    $env:STOCKFLOW_JWT_KEY_ID = (Get-FileHash "$private\jwt-public.pem").Hash
    $env:STOCKFLOW_JWT_ISSUER = 'https://localhost:8443'
    $env:STOCKFLOW_JWT_AUDIENCE = 'stockflow-api'
    $env:STOCKFLOW_BROWSER_ALLOWED_ORIGINS = 'https://localhost:4200'
    $env:SMTP_HOST = '127.0.0.1'
    $env:SMTP_PORT = '1025'
    $env:SMTP_TLS = 'false'
    $env:SMTP_AUTH = 'false'
    $env:SMTP_FROM = 'stockflow@localhost'
    if ($Action -eq 'Bootstrap') { & java -jar $jar bootstrap-admin }
    else { & java -jar $jar }
    if ($LASTEXITCODE) { throw 'Development backend exited unsuccessfully.' }
}

function Start-DevelopmentFrontend {
    Assert-LoopbackPort 4200 $false
    Assert-LoopbackPort 4201 $false
    $env:NODE_EXTRA_CA_CERTS = "$private\localhost.pem"
    $env:NODE_OPTIONS = '--dns-result-order=ipv4first'
    $ng = 'node_modules\@angular\cli\bin\ng.js'
    if (!(Test-Path "$frontend\$ng")) { throw 'Run npm ci in frontend first.' }
    $angular = Start-Process -FilePath node.exe -WorkingDirectory $frontend -WindowStyle Hidden -PassThru -ArgumentList @(
        $ng, 'serve', '--host', '127.0.0.1', '--port', '4201'
    ) -RedirectStandardOutput "$private\angular.log" -RedirectStandardError "$private\angular-errors.log"
    try {
        $env:STOCKFLOW_TLS_PFX = $pfx
        $env:STOCKFLOW_TLS_PFX_PASSWORD = $password
        & node "$frontend\scripts\local-https-proxy.mjs"
        if ($LASTEXITCODE) { throw 'HTTPS proxy failed.' }
    } finally {
        if (!$angular.HasExited) { $angular.Kill() }
    }
}

function Initialize-DevelopmentKeys {
    if ($Action -eq 'Keys') {
        New-Item -Path $private -ItemType Directory -ErrorAction Stop | Out-Null
        $acl = Get-Acl -LiteralPath $private
        $acl.SetAccessRuleProtection($true, $false)
        $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User
        $acl.SetOwner($sid)
        $acl.SetAccessRule([Security.AccessControl.FileSystemAccessRule]::new(
            $sid, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow'))
        Set-Acl -LiteralPath $private -AclObject $acl
        $operation = 'create'
    } else {
        $operation = 'renew'
    }
    Assert-PrivateDevelopmentPath $private
    foreach ($name in @('localhost.pfx','localhost.pem','localhost.cer','tls.xml')) {
        if (Test-Path "$private\$name") { throw 'Archive the previous TLS files before renewal.' }
    }
    $secret = New-DevelopmentSecret
    $env:STOCKFLOW_TLS_PFX_PASSWORD = $secret
    $pin = & node "$PSScriptRoot\development-keys.mjs" $operation $private
    if ($LASTEXITCODE -or !$pin) { throw 'Key generation failed.' }
    @{ Password = Protect-Secret $secret; Pin = Protect-Secret $pin; PfxHash = (Get-FileHash $pfx).Hash } |
        Export-Clixml -LiteralPath "$private\tls.xml" -NoClobber
    Write-Output "Review localhost.cer before installing trust. SHA-256 $pin"
}

function Assert-DevelopmentCertificate {
    $env:STOCKFLOW_TLS_PFX_PASSWORD = $password
    $actual = & node "$PSScriptRoot\development-keys.mjs" check $private
    Remove-Item Env:STOCKFLOW_TLS_PFX_PASSWORD
    if ($LASTEXITCODE -or $actual -cne (Read-Secret $tls.Pin) -or (Get-FileHash $pfx).Hash -cne $tls.PfxHash) {
        throw 'The pinned development certificate or keystore changed.'
    }
    $cert = [Security.Cryptography.X509Certificates.X509Certificate2]::new("$private\localhost.cer")
    if (!(Test-Path "Cert:\CurrentUser\Root\$($cert.Thumbprint)") -or !$cert.Verify()) {
        throw 'Review the generated fingerprint and trust only this localhost certificate in CurrentUser\Root.'
    }
    Write-Output "Verified localhost certificate $actual, expires $($cert.NotAfter)."
}

$pfx = "$private\localhost.pfx"
$javaVersion = & java --version
if (@($javaVersion)[0] -notmatch ' 21[. ]') { throw 'Java 21 is required.' }
if ((& node --version) -notmatch '^v22\.(2[2-9]|[3-9]\d)\.') { throw 'Use Node 22.23.5 for this setup.' }

Push-Location $PSScriptRoot
try {
    if ($Action -in 'Keys','Renew') { Initialize-DevelopmentKeys; return }
    Assert-PrivateDevelopmentPath $private
    foreach ($file in Get-ChildItem -LiteralPath $private -Force) {
        Assert-PrivateDevelopmentPath $file.FullName
    }
    Set-Location -LiteralPath $private
    if (Test-Path .env) { throw 'Unexpected .env in private directory.' }
    $tls = Import-Clixml -LiteralPath "$private\tls.xml"
    $password = Read-Secret $tls.Password
    Assert-DevelopmentCertificate
    switch ($Action) {
        'Provision' { Initialize-DevelopmentDatabase }
        'Frontend' { Start-DevelopmentFrontend }
        'Check' {
            Assert-LoopbackPort 1025 $true
            Assert-LoopbackPort 8443 $false
            Assert-LoopbackPort 4200 $false
            Assert-LoopbackPort 4201 $false
            if (!(Test-Path $mysql)) { throw 'MySQL 8.4 client missing.' }
            if (!(Test-Path $jar)) { throw 'Package the backend first.' }
        }
        default { Start-DevelopmentBackend }
    }
} finally {
    Pop-Location
    foreach ($entry in Get-ChildItem Env:) {
        if ($entry.Name -match '^(DB_|SPRING_|SERVER_|STOCKFLOW_|SMTP_|NODE_OPTIONS$)') {
            Remove-Item -LiteralPath "Env:$($entry.Name)"
        }
    }
}
