# Native integration verification

The canonical native integration target is `stockflow_verify` at `127.0.0.1:3306`, using `stockflow_verify_runtime` for the application and `stockflow_verify_migrator` for Flyway. The corresponding credentials are kept in the ignored, owner-protected `backend/.env.verify`; do not print, commit, copy into test output, or otherwise expose them.

For a fresh installation, review the [verification provisioner](../backend/scripts/provision-verification-schema.ps1). Run it once on a dedicated native MySQL 8.4.13 instance only when the schema, accounts and credential file are absent. Enter the administrator password only at the private prompts. Stop and inspect any partial setup before proceeding.

Run the full suite from `backend`.

```powershell
.\mvnw.cmd clean verify '-Dstockflow.test.database=stockflow_verify'
```

`TestDatabaseGuard` selects `stockflow_verify` by default, loads `.env.verify`, checks the exact URL/database/accounts, and performs read-only connected-identity checks before the Spring context starts. Integration tests are rejected for `stockflow_local`, arbitrary schemas, remote hosts, unexpected accounts, and ports other than 3306. The explicit Maven property remains part of the prescribed verification command. The legacy `stockflow_test` branch remains in guard tests for historical compatibility but must never be used.

The test suite may apply the already ordered Flyway chain to the explicitly selected verification schema and perform ordinary test writes there. It must not reset/drop a schema, use Flyway repair/clean, or target `stockflow_local` or `stockflow_test`. Hibernate validates the migrated schema. Keep all applied migrations through V26 immutable; any schema correction requires a new ordered migration after review.

This configuration does not provision MySQL, alter privileges, create schemas, or change database accounts. Native Windows/MySQL remains the only supported verification environment in the current project scope.
