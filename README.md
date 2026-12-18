# StockFlow

StockFlow tracks inventory, procurement and sales across warehouses. A distributor can see how much stock sales can promise and what the remaining inventory is worth after receipts, damage and transfers.

This repository is a curated public source distribution of **StockFlow v1.0.2**. It contains a snapshot of the application and selected documentation. Development history stays in a separate private repository.

## Live recruiter demo

1. [Open StockFlow](https://stockflow.is-cod.in) and sign in with the recruiter details shared privately by the project owner. If you need access, request those details directly from the owner.
2. Open **Inventory** and use the **Warehouse** selector to compare stock at the two demo locations. Select a product to review its movements.
3. Open **Reports**, choose **Inventory Stock Report**, select a warehouse and preview the results. Compare the PDF and Excel exports.
4. Sign out when you finish. This closes only your session.

The shared account has auditor access to synthetic data. Account settings and administration are unavailable. Sessions end after 15 minutes of inactivity or one hour in total. If your session expires, sign in again.

Without signing in, you can browse the [demo records](docs/demo-data.md) and screenshots below.

## Application screenshots

Select a screenshot to view it at full size. [Capture notes](docs/screenshots/README.md)

| Operations dashboard | Inventory balances |
| --- | --- |
| [![Dashboard showing inventory value by warehouse and recent activity](docs/screenshots/01-dashboard.png)](docs/screenshots/01-dashboard.png) | [![Hyderabad stock balances by product](docs/screenshots/02-inventory-balances.png)](docs/screenshots/02-inventory-balances.png) |
| Compare stock value across warehouses and review alerts. | See how five reservations leave 11 of 16 docking stations available. |
| **Purchase orders** | **Goods receipts** |
| [![Purchase orders with suppliers, statuses and totals](docs/screenshots/03-purchase-orders.png)](docs/screenshots/03-purchase-orders.png) | [![Three posted receipts with links to purchase orders](docs/screenshots/04-goods-receipts.png)](docs/screenshots/04-goods-receipts.png) |
| Track approvals and partial deliveries by supplier. | Trace each posted delivery to its purchase order. |
| **Warehouse transfer** | **Reports** |
| [![Partially received transfer from Hyderabad to Bengaluru](docs/screenshots/05-warehouse-transfer.png)](docs/screenshots/05-warehouse-transfer.png) | [![Searchable report catalogue with PDF and XLSX options](docs/screenshots/06-reports.png)](docs/screenshots/06-reports.png) |
| Reconcile four dispatched units with three received and one in transit. | Find stock, valuation and movement reports by category. |

## Implemented business workflows

- Configure products, units, suppliers, quotations, customers and product-to-warehouse mappings.
- Approve opening stock and purchase orders. Receive deliveries in parts and distinguish accepted, damaged and rejected units.
- Reserve sales orders, record manual payment clearance and dispatch against reservations.
- Transfer stock between warehouses, receive partial shipments and review proposed adjustments.
- Investigate changes through movement history, business audit, alerts and reports.

## Engineering highlights

- [Inventory posting](backend/src/main/java/com/stockflow/inventory/InventoryPostingService.java) checks the source document, idempotency key and balance version. Movement, balance and audit writes share a transaction.
- [Weighted-average costing](backend/src/main/java/com/stockflow/inventory/WeightedAverageCosting.java) uses `BigDecimal` and six-place decimal values. Issuing the last unit removes the exact remaining carrying value.
- Sales and transfers compete for the same sellable stock. Balance locks protect reservation checks. [Transfer integration tests](backend/src/test/java/com/stockflow/inventory/WarehouseTransferAndAdjustmentIT.java) exercise competing submissions and rollback after a failed multi-line dispatch.
- [Authorization](backend/src/main/java/com/stockflow/employee/AuthorizationService.java) separates global capabilities from warehouse assignments. Order creators cannot approve their own orders. Angular [coordinates token refresh](frontend/src/app/core/auth/auth.service.ts) across simultaneous requests.

## Technology stack

| Layer | Implementation |
| --- | --- |
| Browser | Angular 22, strict TypeScript, SCSS, Chart.js, Vitest |
| API | Java 21, Spring Boot 4.2, Spring Security, Spring Data JPA, Spring JDBC |
| Persistence | MySQL, Flyway migrations through V26, Hibernate schema validation |
| Hosting | Oracle Cloud, Nginx, managed MySQL HeatWave |

## System architecture

Nginx serves Angular over HTTPS and proxies API requests to a Spring Boot modular monolith. One database lets a business command update several modules atomically. The [architecture diagrams](docs/architecture.md) show the transaction and security boundaries.

## Business demonstration walkthrough

1. Compare the purchase receipts with Hyderabad inventory. Two damaged HDMI cables count toward physical stock but cannot be sold.
2. Find the five Docking Stations reserved for sales in Hyderabad. Of 16 sellable units, 11 remain available there.
3. Follow the transfer to Bengaluru. Four left, three arrived and one remains in transit. Across both warehouses, **87 on hand − 2 damaged − 5 reserved = 80 available**. The unit in transit brings total ownership to 88.

See the [six closing balances and INR valuation](docs/demo-data.md#closing-inventory).

## Local development setup

**Contributors** can install the frontend dependencies with `npm ci` in `frontend` using Angular 22-compatible Node.js and npm 11.6.1. The [independent Windows setup](docs/local-development.md) covers per-user keys, local trust, a fresh MySQL service and HTTPS startup. End-to-end validation on a clean machine is pending.

## Testing and verification

From `frontend`, run `npm test -- --watch=false` and `npm run build -- --configuration production`. See the [interceptor tests](frontend/src/app/core/auth/auth.interceptor.spec.ts).

From `backend`, after [dedicated verification account setup](docs/native-integration-verification.md), run the suite against native MySQL at `127.0.0.1:3306` only. Keep both the pre-context URL and connected-identity checks enabled.

```powershell
.\mvnw.cmd clean verify '-Dstockflow.test.database=stockflow_verify'
```

The original development workspace recorded **544 application tests passed** (229 Angular and 315 backend). Six existing opt-in backend tests were skipped. Maven `clean verify`, TypeScript compilation and the Angular production build succeeded. The existing catalogue stylesheet budget warning remains.

The [transfer listing regression](backend/src/test/java/com/stockflow/inventory/WarehouseTransferAndAdjustmentIT.java) covers a page of three transfers. Loading their lines took three queries before the change and takes one now. Empty pages issue no line query.

Independent Windows setup tooling is implemented and partially verified. Full startup on a clean machine remains deferred.

## Known limitations

The synthetic walkthrough stops before sales payment clearance and dispatch. Returns, structured credit, quarantine case management and transfer discrepancies remain outside the demonstrated workflows. Hosting capacity is limited. The production database configuration encrypts traffic but leaves server identity unverified.

## Technical documentation

[Architecture](docs/architecture.md) · [API client guide](docs/api-client-guide.md) · [OpenAPI](docs/api/openapi.yaml) · [Deployment templates](deploy/README.md) · [Third-party notices](THIRD_PARTY_NOTICES.md)
