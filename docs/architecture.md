# StockFlow architecture

## System context and deployment

Employees use a browser to manage stock across warehouses. Procurement brings stock in, sales commits it to customers, and transfers track stock in transit between locations. The browser displays projections. The backend decides whether a command may change stock.

```mermaid
flowchart LR
    UI[Angular in employee browser] -->|HTTPS requests| Edge[Nginx]
    Edge -->|Static files| UI
    Edge -->|API requests| App[Spring Boot]
    App -->|JDBC over TLS| DB[(Private MySQL HeatWave)]
```

The [deployment templates](../deploy/README.md) illustrate the web and service layers. The managed database profile encrypts traffic without verifying server identity. Recovery time, failover and sustained load capacity remain unmeasured.

## Modular monolith

One [Maven application](../backend/pom.xml) packages the [business modules](../backend/src/main/java/com/stockflow). They share a MySQL schema and Spring transaction management. Spring Data JPA handles entity persistence alongside explicit JDBC queries for locking, projections and multi-table writes. The arrows below show business dependencies, including reads across tables.

```mermaid
flowchart TD
    Supplier[Supplier offers and quotes] --> Purchase[Procurement]
    Catalogue[Products and units] --> Purchase
    Catalogue --> Sales[Customers and sales]
    Purchase -->|Goods receipts| Inventory[Inventory posting]
    Sales -->|Dispatch| Inventory
    Transfers[Transfers and adjustments] --> Inventory
    Sales --> Reservations[Active reservations]
    Transfers --> Reservations
    Reservations --> Queries[Inventory queries]
    Inventory -->|Balances and movements| Queries
```

| Package | Responsibility |
| --- | --- |
| `platform` | HTTP and security configuration, request limits and business audit infrastructure |
| `auth`, `employee` | Credentials, session rotation, recovery, employee lifecycle, global grants and warehouse assignments |
| `catalogue`, `supplier` | Categories, products, units, conversion factors, commercial data, supplier approvals, offers and quotations |
| `warehouse` | Warehouse lifecycle, restrictions and operational controls |
| `inventory` | Product mappings, balances, opening stock, movements, costing, transfers and adjustments |
| `procurement`, `sales` | Purchase orders and receipts, customers, sales orders, reservations, manual clearance and dispatch |
| `reporting` | Dashboard, alerts, reports, audit queries and settings |

## Angular application

[Routes](../frontend/src/app/app.routes.ts) lazy-load standalone screens under [features](../frontend/src/app/features). Procurement groups purchase orders and receipts. Stock operations groups transfers, adjustments and opening requests. Inventory presents balances and movement history. Shared controls live in `shared`. Core authentication and route guards use the employee snapshot for navigation. The server rechecks access for each operation.

## Authentication and authorization

```mermaid
flowchart TD
    UI[Angular] -->|Get CSRF token| CSRF[CSRF cookie and header value]
    CSRF -->|Login with matching header| Login[Authentication service]
    Login -->|Access token and HttpOnly refresh cookie| UI
    UI -->|Bearer request| Security[Spring Security]
    Security -->|Authenticated principal| Access[Live session and employee checks]
    Access --> Scope[Global capability or warehouse scope]
    Scope -->|Allowed| Command[Business operation]
    Scope -->|Denied| Deny[403]
    Security -->|Eligible 401| Refresh[Coordinated refresh with CSRF]
    Refresh -->|Successful rotation| Retry[Retry request once]
```

The [security chain](../backend/src/main/java/com/stockflow/platform/security/SecurityConfiguration.java) requires CSRF protection on unsafe authentication and employee routes even with a bearer token. Business calls use an explicit bearer token. The refresh cookie alone cannot authorize them. [AuthorizationService](../backend/src/main/java/com/stockflow/employee/AuthorizationService.java) checks effective permissions. Warehouse access does not imply global cost access.

[AuthService](../frontend/src/app/core/auth/auth.service.ts) keeps the access token in memory and shares an in-flight refresh observable. Web Locks serialize refresh across tabs where supported. The [interceptor](../frontend/src/app/core/auth/auth.interceptor.ts) limits retries and excludes public authentication requests. A 403 does not trigger refresh. See the [client contract](api-client-guide.md) for session limits, replay and error handling.

## Inventory model and posting

A product-to-warehouse mapping identifies the balance. First enablement creates a zero balance. Physical quantity sums sellable, damaged and quarantined buckets. For each active reservation, remaining quantity equals reserved minus dispatched minus released.

**Available = sellable − remaining active sales reservations − remaining active transfer reservations.**

[InventoryQueryService](../backend/src/main/java/com/stockflow/inventory/InventoryQueryService.java) calculates both sums per mapping. Dispatched transfer units leave source stock before they enter destination stock. Damaged and quarantined units never enter the availability calculation.

The [mapping eligibility query](../backend/src/main/java/com/stockflow/inventory/ProductWarehouseMappingService.java) reports configuration blockers and always returns false for `executionAvailable` and `eligible`. Dedicated workflow services make their own checks. For example, a new receipt line follows this sequence inside the receipt transaction.

```mermaid
sequenceDiagram
    participant P as PurchaseOrderService
    participant I as InventoryPostingService
    participant D as MySQL
    participant A as BusinessAuditService
    P->>D: Lock order and persist receipt and source records
    P->>I: Post owned quantity and value delta
    I->>D: Check source and lock catalogue, warehouse, mapping and balance
    I->>D: Look up mapping and idempotency key
    I->>I: Validate version and quantities for new movement
    I->>D: Insert movement and update versioned balance
    I->>A: Record inventory movement
    A->>D: Write business audit
    I-->>P: Return movement
    P->>D: Complete order updates and receipt audit
    Note over P,D: Spring commits the enclosing transaction on success
```

[Posting](../backend/src/main/java/com/stockflow/inventory/InventoryPostingService.java) returns the existing movement for a matching replay. Reusing a key with a different actor or command causes a conflict. A stale balance version rejects a new movement. A failed command can roll back earlier lines, including their ledger and audit writes.

[WeightedAverageCosting](../backend/src/main/java/com/stockflow/inventory/WeightedAverageCosting.java) uses `BigDecimal` with `DECIMAL(19,6)` bounds. Receipts add quantity times unit cost. An issue removes carrying value in proportion to physical quantity issued, rounded `HALF_UP` to six places. A final issue consumes the residual value exactly. See [costing tests](../backend/src/test/java/com/stockflow/inventory/WeightedAverageCostingTest.java).

## Order and transfer lifecycles

- **Procurement.** [PurchaseOrderService](../backend/src/main/java/com/stockflow/procurement/PurchaseOrderService.java) captures offer, quotation and unit conversion details. A recently authenticated Super Admin other than the creator decides a submitted order. Warehouse inventory managers can receive approved or partially received orders. Accepted units enter sellable stock, damaged units enter damaged stock and rejected units add no owned quantity. See [receipt tests](../backend/src/test/java/com/stockflow/supplier/PurchaseToReceiptIT.java).
- **Sales.** [Submission](../backend/src/main/java/com/stockflow/sales/SalesOrderService.java) locks balances, checks both reservation types and reserves in base units before independent approval. Approval leaves stock on hand. Manual payment clearance confirms the order. Partial or full dispatch consumes reservations and posts issues. Rejection or cancellation releases outstanding reservations. The [integration test](../backend/src/test/java/com/stockflow/sales/SalesOrderFlowIT.java) goes beyond the demo's approved order.
- **Transfers.** [WarehouseTransferService](../backend/src/main/java/com/stockflow/inventory/WarehouseTransferService.java) locks both warehouses in ID order and reserves valued source stock on submission. An independent Super Admin decides. Rejection releases reservations. Source dispatch moves quantity and carrying value into transit. Destination receipt posts the received share of that value. Cancellation releases only undispatched quantities. Goods already in transit can still arrive.
- **Corrections.** Opening stock and adjustments require independent decisions. Approved adjustments check the balance version and protect reservations. Rejection leaves stock unchanged. Full quarantine case management and transfer discrepancy resolution remain outside these flows.

## Data ownership and concurrency tradeoffs

Flyway owns schema changes. Hibernate validates them. The [V21 Java migration](../backend/src/main/java/db/migration/V21__inventory_buckets_and_immutable_posting_ledger.java) introduces buckets and the movement ledger. [SQL migrations](../backend/src/main/resources/db/migration) V22 through V26 add opening approval, procurement, sales reservations, transfers and adjustments, then reporting and settings.

Sales and transfer commands use `READ_COMMITTED` and lock balance rows before calculating remaining stock. Posting also locks the category hierarchy guard, category rows and the warehouse lifecycle guard. These broad locks stabilize shared lifecycle decisions, but unrelated products and warehouses can contend. A shared database simplifies atomic writes at the cost of coupling modules to common tables and lock order.

[Competing posting](../backend/src/test/java/com/stockflow/inventory/InventoryPostingConcurrencyIT.java) and [transfer tests](../backend/src/test/java/com/stockflow/inventory/WarehouseTransferAndAdjustmentIT.java) check lost updates, overlapping reservations, opposite directions and rollback. They establish specific correctness cases. Throughput under contention requires separate measurement.

## Incremental maintenance

Keep the modular monolith and its transaction boundaries. [WarehouseTransferService](../backend/src/main/java/com/stockflow/inventory/WarehouseTransferService.java) coordinates authorization, reservations, valuation, posting and audit. Keeping these steps together makes rollback visible, but makes individual policies harder to review. Extract pure validation and row mapping first. Changes to lock scope need contention measurements and competing-writer tests.

The transfer list reads the authorized page before loading lines for those IDs in one query. Header order drives the response and each group retains line ID order. Cost visibility remains a projection decision. The query count is bounded, but row volume depends on the products per transfer.

[ApiExceptionHandler](../backend/src/main/java/com/stockflow/platform/errors/ApiExceptionHandler.java) centralizes HTTP errors across modules. Broad exception mappings can obscure which business condition failed. Pin status codes and problem details with contract tests before narrowing mappings.

The [stock operations page](../frontend/src/app/features/stock-operations/stock-operations-page.component.ts) still coordinates tabs, lookup requests, forms and approval dialogs. List and detail presentation can move into smaller components incrementally. Keep request cancellation and warehouse selection together until tests cover the new ownership boundary.
