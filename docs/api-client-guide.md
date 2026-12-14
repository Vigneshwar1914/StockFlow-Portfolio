# StockFlow API client guide

The Angular application uses the [HTTP API](api/openapi.yaml) for accounts, employee access, catalogue and supplier management, warehouses, inventory, purchasing, customers, sales, transfers, adjustments, dashboards, alerts, reports, audit and settings. Send `API-Version: 1.0`. The server defaults to this version and accepts no other version.

## Browser authentication

1. Call `GET /api/auth/csrf` with credentials enabled. The response provides the header name and token, and the browser receives the matching `XSRF-TOKEN` cookie.
2. Cookie-authenticated operations and authentication/account lifecycle operations require the `XSRF-TOKEN` cookie and matching `X-XSRF-TOKEN` header on unsafe requests. This includes login, recovery, activation, password reset, refresh, logout, session revocation, logout-all, password change, and employee administration. Use the exact configured CORS origin. Do not set a wildcard origin when credentials are enabled.
3. Keep the returned access token in application memory only. Send it as `Authorization: Bearer <access-token>` for protected API calls. Do not put it in localStorage, sessionStorage, URLs, logs, analytics, error reports, or persistent browser caches.
4. The refresh token is carried by the HttpOnly cookie and is unavailable to JavaScript. A refresh request rotates it. Coordinate simultaneous refresh attempts through one shared in-flight promise/observable; retry an unauthorized API request at most once after refresh. A replayed refresh token revokes that session family and requires a fresh login.
5. Treat 401 as an expired or invalid authentication state: attempt one coordinated refresh where appropriate, then clear the in-memory access token and show the sign-in flow. Treat 403 as an authorization/CSRF denial; do not automatically refresh or repeat the request. Acquire a fresh CSRF token when the CSRF cookie/header pair is missing or rejected.
6. On logout, call the current-session or all-sessions route with bearer and CSRF credentials. The server revokes the session and clears the refresh cookie. Clear in-memory state on completion and when the session expires.
7. Login returns `409 Conflict` when the account already has three active sessions. Sign out of an existing session and retry; the rejected login creates no session or tokens and does not revoke existing sessions. This conflict is not an expired-token response and must not trigger refresh.

The refresh cookie defaults to `Secure`, `HttpOnly`, host-only, `SameSite=Strict`, and path `/api/auth`. Configure TLS and an explicit `STOCKFLOW_BROWSER_ALLOWED_ORIGINS` allowlist before using a browser client. The development JWT feature flag is off by default. When enabling it, configure valid external key files, key ID, issuer, and audience; startup fails closed if the signing configuration is incomplete or mismatched.

## Bearer-authenticated business APIs

Send an explicit `Authorization: Bearer <access-token>` header for catalogue and other business API calls. These Bearer-only requests do not require CSRF tokens. The access token must map to an active employee and live session; refresh cookies and ambient session cookies do not authenticate business APIs. Unsafe authentication and employee requests retain CSRF checks even when a Bearer token is also present.

Product master routes are under `/api/products`. Active employees with a live session may read non-sensitive product data. Product master writes require `PRODUCT_MANAGE` through an effective global grant or Super Admin authority. Commercial fields have separate permissions. Create without `sku` to request an automatically allocated SKU; send a manual SKU to use a chosen canonical value. Include `expectedVersion` on updates and lifecycle operations. Product activation validates the selected category and all of its ancestors, plus the base unit.

## Inventory reads

Use `GET /api/inventory/balances` with a readable `warehouseId`. Only a Super Admin may omit it. `GET /api/inventory/movements` requires a warehouse and accepts an optional `mappingId`. Both pages include product name, SKU and base unit. Cost fields may be absent. Never substitute zero for a withheld value.

Use the returned `availableQuantity`. It already subtracts remaining active sales and transfer reservations from sellable stock. Retain `balanceVersion` for conditional writes. On a stale version, reload and review before resubmitting. Mapping eligibility reports configuration only. Dedicated workflows enforce their own posting checks.

## Employee operations

`GET /api/employees/me` returns the authenticated employee's safe identity, current role/warehouse scopes, and `globalCapabilities`: the effective organization-wide capability snapshot derived from active compatible grants and inherent Super Admin authority. The capability array may be empty. It is separate from warehouse assignments, returned only for the caller, and is a no-store presentation/navigation snapshot; refresh it by requesting `/api/employees/me` again. Never use it as a substitute for backend authorization: protected operations recheck the live grant, employee and session. Employee administration endpoints require a current organization-wide Super Admin and are rechecked inside service transactions. Listing uses zero-based `page` (default `0`) and `size` (default `25`, maximum `100`), with optional `search`, `lifecycle`, `role`, and `warehouse` filters. Warehouse scope and Auditor read-only policy are enforced by the backend.

Passwords and one-time codes belong only in validated JSON request bodies sent over TLS. Do not log request bodies or retain secrets in client telemetry. Error responses use RFC 9457 `application/problem+json`; login and recovery failures intentionally avoid disclosing whether an account exists. Unexpected application errors omit exception messages and stack traces. Sensitive authentication responses are `Cache-Control: no-store`.

Unsafe `/api` request bodies are limited to 1 MiB by default (configurable with `stockflow.security.max-request-body-bytes`, bounded from 1 KiB to 10 MiB). Larger requests receive a 413 Problem Details response before JSON parsing.

## Supplier authorization and UI visibility

The authoritative supplier master read rule is `SUPPLIER_MANAGE` **or** `CATALOGUE_READ`. Supplier master management requires `SUPPLIER_MANAGE`. `COMMERCIAL_READ` and `PURCHASE_COST_READ` do not independently authorize supplier master reads. Warehouse role assignments do not grant supplier master access. These rules are evaluated from effective global capabilities, not role labels or warehouse assignments.

Supplier offers have a separate backend rule: reads allow `SUPPLIER_MANAGE`, `COMMERCIAL_READ`, or `PURCHASE_COST_READ`; mutations require `SUPPLIER_MANAGE`. `CATALOGUE_READ` alone does not authorize supplier offer access. Backend endpoints remain authoritative and recheck permissions on every request.

Show GSTIN values and GSTIN search controls only when the current effective capabilities include `SUPPLIER_MANAGE`. The backend enforces this boundary: supplier detail and list responses omit GSTIN for other readers, and GSTIN-filtered supplier searches require `SUPPLIER_MANAGE` (otherwise they return 403). Other supplier master read permissions do not imply GSTIN access.
