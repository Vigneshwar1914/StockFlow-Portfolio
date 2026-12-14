param()

$ErrorActionPreference = 'Stop'
$allowedOriginsVariable = 'STOCKFLOW_BROWSER_ALLOWED_ORIGINS'
$hadPreviousValue = Test-Path -LiteralPath "Env:$allowedOriginsVariable"
$previousValue = [Environment]::GetEnvironmentVariable($allowedOriginsVariable, 'Process')
# Local Mailpit is loopback-only and does not advertise STARTTLS or AUTH.
$smtpOverrides = @{
    SMTP_HOST = '127.0.0.1'
    SMTP_PORT = '1025'
    SMTP_AUTH = 'false'
    SMTP_TLS = 'false'
    SMTP_USERNAME = ''
    SMTP_PASSWORD = ''
    SMTP_FROM = 'stockflow@localhost'
}
$previousSmtpEnvironment = @{}
foreach ($name in $smtpOverrides.Keys) {
    $previousSmtpEnvironment[$name] = @{
        WasSet = Test-Path -LiteralPath "Env:$name"
        Value = [Environment]::GetEnvironmentVariable($name, 'Process')
    }
}
$protectedLauncher = Join-Path $env:LOCALAPPDATA 'StockFlow\runtime-m2\Start-StockFlow-Local-HTTPS.ps1'
$powershell = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'

if (-not (Test-Path -LiteralPath $protectedLauncher -PathType Leaf)) {
    throw 'The existing protected StockFlow local HTTPS launcher is unavailable.'
}

try {
    $env:STOCKFLOW_BROWSER_ALLOWED_ORIGINS = 'https://localhost:4200'
    foreach ($name in $smtpOverrides.Keys) {
        [Environment]::SetEnvironmentVariable($name, $smtpOverrides[$name], 'Process')
    }
    $arguments = '-NoLogo -NoProfile -ExecutionPolicy Bypass -File "{0}"' -f $protectedLauncher
    $process = Start-Process -FilePath $powershell -ArgumentList $arguments -PassThru -Wait -NoNewWindow
    if ($process.ExitCode -ne 0) {
        throw "The protected StockFlow launcher exited with code $($process.ExitCode)."
    }
}
finally {
    if ($hadPreviousValue) {
        [Environment]::SetEnvironmentVariable($allowedOriginsVariable, $previousValue, 'Process')
    }
    else {
        Remove-Item -LiteralPath "Env:$allowedOriginsVariable" -ErrorAction SilentlyContinue
    }
    foreach ($name in $smtpOverrides.Keys) {
        $previous = $previousSmtpEnvironment[$name]
        if ($previous.WasSet) {
            [Environment]::SetEnvironmentVariable($name, $previous.Value, 'Process')
        }
        else {
            Remove-Item -LiteralPath "Env:$name" -ErrorAction SilentlyContinue
        }
    }
}
