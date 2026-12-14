# StockFlow demonstration data

## How the sample transactions affect stock

Follow the [six screenshots](../README.md#application-screenshots) alongside these synthetic records. The sales order and warehouse transfer illustrate two different reasons stock can be unavailable.

| Record type | Count | Record type | Count |
| --- | ---: | --- | ---: |
| Warehouses | 2 | Employees including Super Admin | 6 |
| Categories | 2 | Products | 4 |
| Suppliers | 2 | Supplier offers | 4 |
| Customers | 1 | Product warehouse mappings | 6 |
| Opening stock entries | 6 | Purchase orders | 6 |
| Goods receipts | 3 | Sales orders | 1 |
| Sales dispatches | 0 | Warehouse transfers | 1 |
| Stock adjustments | 2 | Inventory balances | 6 |

1. Start with the six enabled mappings. Trace the approved opening entries to 72 PCS worth INR 2,01,450. Compare the six purchase orders with three receipts. After receipts, 89 PCS worth INR 2,62,850 included two damaged HDMI cables.
2. Compare the approved sales order with Hyderabad availability. Its five Docking Stations remain on hand. Payment clearance and dispatch were not provisioned.
3. Follow the transfer from Hyderabad to Bengaluru. Four Docking Stations left and three arrived. The transfer is `PARTIALLY_RECEIVED`. Dispatch closed the transfer reservation while one unit remains in transit.
4. Compare the approved Hyderabad Managed Switch adjustment (one unit removed, INR 5,400) with the rejected Bengaluru Access Point adjustment (no posting). Use authorized audit history to trace decisions.

### Closing inventory

Quantities are PCS. All six rows have zero quarantined and zero transfer-reserved units. Compared with dispatching the order, keeping the five units at INR 7,120 each adds INR 35,600 to Hyderabad on-hand value while leaving availability unchanged.

| Warehouse | Product | Sellable | Damaged | On hand | Sales reserved | Available | Carrying value (INR) |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Hyderabad | Docking Station | 16 | 0 | 16 | 5 | 11 | 1,13,920 |
| Bengaluru | Docking Station | 9 | 0 | 9 | 0 | 9 | 64,560 |
| Hyderabad | HDMI Cable | 37 | 2 | 39 | 0 | 37 | 24,900 |
| Bengaluru | HDMI Cable | 15 | 0 | 15 | 0 | 15 | 9,750 |
| Hyderabad | Managed Switch | 3 | 0 | 3 | 0 | 3 | 16,200 |
| Bengaluru | Wi-Fi 6 Access Point | 5 | 0 | 5 | 0 | 5 | 21,000 |
| **Total** | | **85** | **2** | **87** | **5** | **80** | **2,50,330** |

Hyderabad carries INR 1,55,020 and Bengaluru INR 95,310. Adding 1 PCS in transit worth INR 7,120 gives **88 PCS owned worth INR 2,57,450**.
