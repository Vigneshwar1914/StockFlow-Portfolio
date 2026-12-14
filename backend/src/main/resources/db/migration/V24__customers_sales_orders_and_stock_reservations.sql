ALTER TABLE global_capabilities DROP CHECK ck_global_capability_code;
ALTER TABLE global_capabilities ADD CONSTRAINT ck_global_capability_code CHECK (capability_code IN
 ('CATEGORY_MANAGE','PRODUCT_MANAGE','BARCODE_CONVERSION_MANAGE','SELLING_PRICE_READ','SELLING_PRICE_MANAGE',
  'PURCHASE_COST_READ','PURCHASE_COST_MANAGE','SUPPLIER_MANAGE','CATALOGUE_READ','COMMERCIAL_READ','CUSTOMER_MANAGE'));
INSERT INTO global_capabilities(capability_code,description) VALUES('CUSTOMER_MANAGE','Manage customer records');
INSERT INTO global_role_capabilities(role_code,capability_code) VALUES('SALES_MANAGER','CUSTOMER_MANAGE');

CREATE TABLE customers (
 id BINARY(16) NOT NULL PRIMARY KEY, customer_code VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 legal_name VARCHAR(200) NOT NULL, contact_name VARCHAR(200) NULL, email VARCHAR(254) NULL, phone VARCHAR(32) NULL,
 gstin VARCHAR(15) CHARACTER SET ascii COLLATE ascii_bin NULL, payment_terms VARCHAR(200) NULL,
 billing_line1 VARCHAR(200) NOT NULL, billing_line2 VARCHAR(200) NULL, billing_city VARCHAR(120) NOT NULL,
 billing_state VARCHAR(120) NOT NULL, billing_postal_code VARCHAR(16) NOT NULL,
 shipping_line1 VARCHAR(200) NOT NULL, shipping_line2 VARCHAR(200) NULL, shipping_city VARCHAR(120) NOT NULL,
 shipping_state VARCHAR(120) NOT NULL, shipping_postal_code VARCHAR(16) NOT NULL,
 lifecycle_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DRAFT',
 created_by BINARY(16) NOT NULL, reviewer_employee_id BINARY(16) NULL, decision_reason VARCHAR(1000) NULL,
 created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 decided_at TIMESTAMP(6) NULL, version BIGINT NOT NULL DEFAULT 0,
 CONSTRAINT uq_customer_code UNIQUE(customer_code), CONSTRAINT uq_customer_gstin UNIQUE(gstin),
 CONSTRAINT fk_customer_creator FOREIGN KEY(created_by) REFERENCES employees(id),
 CONSTRAINT fk_customer_reviewer FOREIGN KEY(reviewer_employee_id) REFERENCES employees(id),
 CONSTRAINT ck_customer_status CHECK(lifecycle_status IN ('DRAFT','PENDING_APPROVAL','ACTIVE','REJECTED','SUSPENDED','ARCHIVED')),
 CONSTRAINT ck_customer_version CHECK(version>=0),
 INDEX ix_customer_name_status(legal_name,lifecycle_status,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE sales_orders (
 id BINARY(16) NOT NULL PRIMARY KEY, order_number VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 idempotency_key BINARY(16) NOT NULL, customer_id BINARY(16) NOT NULL, warehouse_id BINARY(16) NOT NULL,
 status VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, currency CHAR(3) NOT NULL DEFAULT 'INR',
 net_total DECIMAL(19,2) NOT NULL, tax_total DECIMAL(19,2) NOT NULL, order_total DECIMAL(19,2) NOT NULL,
 created_by BINARY(16) NOT NULL, reviewer_employee_id BINARY(16) NULL, reason VARCHAR(1000) NOT NULL,
 decision_reason VARCHAR(1000) NULL, cancel_reason VARCHAR(1000) NULL, version BIGINT NOT NULL DEFAULT 0,
 created_at TIMESTAMP(6) NOT NULL, submitted_at TIMESTAMP(6) NULL, decided_at TIMESTAMP(6) NULL,
 CONSTRAINT uq_sales_order_number UNIQUE(order_number), CONSTRAINT uq_sales_order_idempotency UNIQUE(idempotency_key),
 CONSTRAINT fk_sales_customer FOREIGN KEY(customer_id) REFERENCES customers(id),
 CONSTRAINT fk_sales_warehouse FOREIGN KEY(warehouse_id) REFERENCES warehouses(id),
 CONSTRAINT fk_sales_creator FOREIGN KEY(created_by) REFERENCES employees(id),
 CONSTRAINT fk_sales_reviewer FOREIGN KEY(reviewer_employee_id) REFERENCES employees(id),
 CONSTRAINT ck_sales_status CHECK(status IN ('DRAFT','PENDING_APPROVAL','APPROVED','REJECTED','AWAITING_PAYMENT','CONFIRMED','PARTIALLY_DISPATCHED','DISPATCHED','CANCELLED','PARTIALLY_CANCELLED')),
 CONSTRAINT ck_sales_total CHECK(net_total>=0 AND tax_total>=0 AND order_total=net_total+tax_total),
 CONSTRAINT ck_sales_version CHECK(version>=0),
 INDEX ix_sales_warehouse_status_time(warehouse_id,status,created_at,id), INDEX ix_sales_customer_status_time(customer_id,status,created_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE sales_order_lines (
 id BINARY(16) NOT NULL PRIMARY KEY, sales_order_id BINARY(16) NOT NULL, product_id BINARY(16) NOT NULL,
 mapping_id BINARY(16) NOT NULL, unit_code VARCHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 conversion_factor_snapshot DECIMAL(19,6) NOT NULL, ordered_quantity DECIMAL(19,6) NOT NULL,
 dispatched_quantity DECIMAL(19,6) NOT NULL DEFAULT 0, selling_unit_price DECIMAL(19,6) NOT NULL,
 discount_percent DECIMAL(7,4) NOT NULL, gst_rate DECIMAL(7,4) NOT NULL,
 net_amount DECIMAL(19,2) NOT NULL, tax_amount DECIMAL(19,2) NOT NULL, line_total DECIMAL(19,2) NOT NULL,
 version BIGINT NOT NULL DEFAULT 0,
 CONSTRAINT uq_sales_line_product UNIQUE(sales_order_id,product_id), CONSTRAINT uq_sales_line_identity UNIQUE(id,sales_order_id),
 CONSTRAINT fk_sales_line_order FOREIGN KEY(sales_order_id) REFERENCES sales_orders(id),
 CONSTRAINT fk_sales_line_product FOREIGN KEY(product_id) REFERENCES products(id),
 CONSTRAINT fk_sales_line_mapping FOREIGN KEY(mapping_id) REFERENCES product_warehouse_mappings(id),
 CONSTRAINT fk_sales_line_unit FOREIGN KEY(unit_code) REFERENCES units_of_measure(unit_code),
 CONSTRAINT ck_sales_line_quantity CHECK(ordered_quantity>0 AND dispatched_quantity>=0 AND dispatched_quantity<=ordered_quantity),
 CONSTRAINT ck_sales_line_price CHECK(conversion_factor_snapshot>0 AND selling_unit_price>=0 AND discount_percent BETWEEN 0 AND 100 AND gst_rate BETWEEN 0 AND 100),
 CONSTRAINT ck_sales_line_total CHECK(net_amount>=0 AND tax_amount>=0 AND line_total=net_amount+tax_amount),
 INDEX ix_sales_line_mapping(mapping_id,sales_order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE inventory_reservations (
 id BINARY(16) NOT NULL PRIMARY KEY, sales_order_id BINARY(16) NOT NULL, sales_order_line_id BINARY(16) NOT NULL,
 mapping_id BINARY(16) NOT NULL, reserved_quantity DECIMAL(19,6) NOT NULL,
 dispatched_quantity DECIMAL(19,6) NOT NULL DEFAULT 0, released_quantity DECIMAL(19,6) NOT NULL DEFAULT 0,
 status VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE', version BIGINT NOT NULL DEFAULT 0,
 created_at TIMESTAMP(6) NOT NULL,
 CONSTRAINT uq_reservation_line UNIQUE(sales_order_line_id),
 CONSTRAINT fk_reservation_order FOREIGN KEY(sales_order_id) REFERENCES sales_orders(id),
 CONSTRAINT fk_reservation_line FOREIGN KEY(sales_order_line_id,sales_order_id) REFERENCES sales_order_lines(id,sales_order_id),
 CONSTRAINT fk_reservation_mapping FOREIGN KEY(mapping_id) REFERENCES product_warehouse_mappings(id),
 CONSTRAINT ck_reservation_qty CHECK(reserved_quantity>0 AND dispatched_quantity>=0 AND released_quantity>=0 AND dispatched_quantity+released_quantity<=reserved_quantity),
 CONSTRAINT ck_reservation_status CHECK(status IN ('ACTIVE','CLOSED')),
 INDEX ix_reservation_active_mapping(status,mapping_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE sales_payment_clearances (
 id BINARY(16) NOT NULL PRIMARY KEY, sales_order_id BINARY(16) NOT NULL, external_reference VARCHAR(120) NOT NULL,
 amount DECIMAL(19,2) NOT NULL, cleared_by BINARY(16) NOT NULL, cleared_at TIMESTAMP(6) NOT NULL,
 CONSTRAINT uq_sales_payment_order UNIQUE(sales_order_id), CONSTRAINT uq_sales_payment_reference UNIQUE(external_reference),
 CONSTRAINT fk_sales_payment_order FOREIGN KEY(sales_order_id) REFERENCES sales_orders(id),
 CONSTRAINT fk_sales_payment_actor FOREIGN KEY(cleared_by) REFERENCES employees(id), CONSTRAINT ck_sales_payment_amount CHECK(amount>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE sales_dispatches (
 id BINARY(16) NOT NULL PRIMARY KEY, dispatch_number VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 sales_order_id BINARY(16) NOT NULL, warehouse_id BINARY(16) NOT NULL, idempotency_key BINARY(16) NOT NULL,
 request_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 status VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, dispatched_by BINARY(16) NOT NULL,
 reason VARCHAR(1000) NOT NULL, correlation_id BINARY(16) NOT NULL, dispatched_at TIMESTAMP(6) NOT NULL,
 CONSTRAINT uq_dispatch_number UNIQUE(dispatch_number), CONSTRAINT uq_dispatch_key UNIQUE(idempotency_key),
 CONSTRAINT fk_dispatch_order FOREIGN KEY(sales_order_id) REFERENCES sales_orders(id),
 CONSTRAINT fk_dispatch_warehouse FOREIGN KEY(warehouse_id) REFERENCES warehouses(id),
 CONSTRAINT fk_dispatch_actor FOREIGN KEY(dispatched_by) REFERENCES employees(id),
 CONSTRAINT ck_dispatch_status CHECK(status='POSTED'), INDEX ix_dispatch_order_time(sales_order_id,dispatched_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE sales_dispatch_lines (
 id BINARY(16) NOT NULL PRIMARY KEY, dispatch_id BINARY(16) NOT NULL, sales_order_line_id BINARY(16) NOT NULL,
 dispatched_quantity DECIMAL(19,6) NOT NULL, stock_movement_id BINARY(16) NULL,
 CONSTRAINT uq_dispatch_order_line UNIQUE(dispatch_id,sales_order_line_id), CONSTRAINT uq_dispatch_movement UNIQUE(stock_movement_id),
 CONSTRAINT fk_dispatch_line_header FOREIGN KEY(dispatch_id) REFERENCES sales_dispatches(id),
 CONSTRAINT fk_dispatch_line_order FOREIGN KEY(sales_order_line_id) REFERENCES sales_order_lines(id),
 CONSTRAINT fk_dispatch_line_movement FOREIGN KEY(stock_movement_id) REFERENCES stock_movements(id),
 CONSTRAINT ck_dispatch_line_quantity CHECK(dispatched_quantity>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
