# Native Windows development

## Fresh clone

**Verification status** — The independent setup scripts are implemented and partially verified in the local source. Complete startup on a clean Windows machine is deferred. The deployed v1.0.0 release predates this workflow.

Install JDK 21, PowerShell, Angular 22-compatible Node.js and npm 11.6.1. The backend includes its Maven Wrapper. From `frontend`, run `npm ci` and `npm test -- --watch=false` for frontend checks. Neither command provisions the application or database.

## Independent startup on a clean Windows machine

Use a non-elevated Windows account and a fresh checkout on a dedicated development machine. Provisioning requires an empty MySQL service.

Use Windows PowerShell 5.1, a JDK 21 on PATH including keytool (21.0.13 locally), Node 22.23.5, npm 11.6.1, Mailpit and native MySQL Community 8.4. Use the standard MySQL Server 8.4 installation directory and a dedicated service on 127.0.0.1 port 3306. The verification provisioner separately requires 8.4.13. Keep MySQL partial_revokes OFF for the escaped database grants. Keep TCP and mail listeners local. Start Mailpit in its own window.

```powershell
mailpit --smtp 127.0.0.1:1025 --listen 127.0.0.1:8025
```

Start at the repository root in a clean shell with no database, Spring, server, Node option or StockFlow overrides. Do not copy an .env file. Use a separate PowerShell process per invocation to limit secret lifetime. Review the [launcher](../backend/scripts/Start-IndependentDevelopment.ps1) and [target guards](../backend/scripts/Development-Guard.ps1) first.

```powershell
Push-Location frontend
npm ci
Pop-Location
Push-Location backend
.\mvnw.cmd package
Pop-Location
.\backend\scripts\tests\Development.Tests.ps1
node backend/scripts/tests/development-keys.test.mjs
powershell.exe -NoProfile -File .\backend\scripts\Start-IndependentDevelopment.ps1 Keys
```

Stop on any error. Packaging runs unit tests. Use the separate guarded verification procedure below for integration tests. Keys creates an owner-only directory outside the checkout. Windows DPAPI protects the database and PFX passwords and the certificate pin for this user. The JWT private PEM relies on the directory ACL. Never share this directory or run under another identity.

### Trust and renewal

Keys prints the SHA-256 fingerprint of a new 180-day self-signed localhost server certificate. This path pins the leaf directly. It creates no reusable CA. Compare the printed value, ignoring separators, with the file hash. Inspect the subject, DNS SAN localhost, server authentication usage, CA false and validity dates.

```powershell
$local = Join-Path $env:LOCALAPPDATA 'StockFlow-Independent'
Get-FileHash "$local\localhost.cer" -Algorithm SHA256
certutil.exe -dump "$local\localhost.cer"
```

Only after a match and explicit local trust approval, import that certificate for this user. Record the returned thumbprint for removal.

```powershell
Import-Certificate -FilePath "$local\localhost.cer" -CertStoreLocation Cert:\CurrentUser\Root
powershell.exe -NoProfile -File .\backend\scripts\Start-IndependentDevelopment.ps1 Check
```

Check verifies file permissions, the pin, validity, localhost SAN, self-signature, Windows trust, PFX hash and password, the packaged JAR, MySQL client presence and mail and application ports. It does not log into MySQL. If Windows policy disallows direct trust, stop. Never turn off browser or proxy verification.

For renewal, stop both processes. Locate the recorded thumbprint in CurrentUser Root, compare its certificate with the archived fingerprint and remove only that entry through certmgr.msc. Archive localhost.cer, localhost.pem, localhost.pfx and tls.xml together in a protected location outside the checkout. Run the Keys command with `Renew` instead, repeat fingerprint review, import and Check, then restart. Keep the JWT and database files in place. Remove the exact development trust entry when retiring the installation.

### Provisioning and startup

Only on the empty, dedicated service, run the following once. The MySQL client prompts privately twice, for inspection and creation. Never store or pass the administrator password as an argument.

```powershell
powershell.exe -NoProfile -File .\backend\scripts\Start-IndependentDevelopment.ps1 Provision
```

The only target is `jdbc:mysql://127.0.0.1:3306/stockflow_local`. Provision refuses existing schema, dedicated users or database configuration. It creates sf_dev_runtime for DML and sf_dev_migrator with additional Flyway privileges. If a step fails, preserve database.xml, stop and inspect partial state with the authorized local DBA. Do not rerun against existing resources.

With the backend stopped, confirm the operator is authorized to initialize the first administrator on stockflow_local. Run the launcher from a private console. Enter the assigned employee code, verified email, first name and a unique password at the prompts. Never pass the password on the command line. Bootstrap is a one-time operation.

```powershell
powershell.exe -NoProfile -File .\backend\scripts\Start-IndependentDevelopment.ps1 Bootstrap
```

After commit confirmation, start Backend and Frontend from the repository root in **separate** terminals, in order.

```powershell
powershell.exe -NoProfile -File .\backend\scripts\Start-IndependentDevelopment.ps1 Backend
```

```powershell
powershell.exe -NoProfile -File .\backend\scripts\Start-IndependentDevelopment.ps1 Frontend
```

Check HTTPS at localhost port 8443, then open https://localhost:4200 after Angular compiles. Inspect angular.log and angular-errors.log in the private directory if needed. Verify login, refresh, logout and a local recovery email at http://127.0.0.1:8025. Stop listeners with Ctrl+C. Keep all local credentials and mail out of logs and Git.

For optional synthetic data preview the [existing provisioner](../scripts/demo-data/Provision-StockFlowDemo.ps1) using `.\scripts\demo-data\Provision-StockFlowDemo.ps1 -ApiBaseUri https://localhost:8443 -WhatIf`. Review the plan and obtain separate approval and a verified protected backup before applying. Use only the tool's existing guarded Apply workflow in a separate operator shell with DB_URL set to the exact development URL and TargetBackupPath pointing to the backup. Never use the verification schema for demo data.

## Verification is separate

Use [guarded native verification](native-integration-verification.md) only. The [verification provisioner](../backend/scripts/provision-verification-schema.ps1) expects MySQL 8.4.13 and an absent verification schema, accounts and credential file. It does not provision development. Do not rerun provisioning against existing resources. Never save the MySQL root password or reset databases. Both [guard checks](../backend/src/test/java/com/stockflow/platform/database/TestDatabaseGuard.java) must run before the Spring context starts.
