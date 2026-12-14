CREATE TABLE warehouse_transfers (
 id BINARY(16) NOT NULL PRIMARY KEY, transfer_number VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 idempotency_key BINARY(16) NOT NULL, source_warehouse_id BINARY(16) NOT NULL, destination_warehouse_id BINARY(16) NOT NULL,
 status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, created_by BINARY(16) NOT NULL,
 reviewer_employee_id BINARY(16) NULL, reason VARCHAR(1000) NOT NULL, decision_reason VARCHAR(1000) NULL,
 cancel_reason VARCHAR(1000) NULL, correlation_id BINARY(16) NOT NULL, created_at TIMESTAMP(6) NOT NULL,
 submitted_at TIMESTAMP(6) NULL, decided_at TIMESTAMP(6) NULL, version BIGINT NOT NULL DEFAULT 0,
 CONSTRAINT uq_transfer_number UNIQUE(transfer_number), CONSTRAINT uq_transfer_idempotency UNIQUE(idempotency_key),
 CONSTRAINT fk_transfer_source_warehouse FOREIGN KEY(source_warehouse_id) REFERENCES warehouses(id) ON DELETE RESTRICT,
 CONSTRAINT fk_transfer_destination_warehouse FOREIGN KEY(destination_warehouse_id) REFERENCES warehouses(id) ON DELETE RESTRICT,
 CONSTRAINT fk_transfer_creator FOREIGN KEY(created_by) REFERENCES employees(id) ON DELETE RESTRICT,
 CONSTRAINT fk_transfer_reviewer FOREIGN KEY(reviewer_employee_id) REFERENCES employees(id) ON DELETE RESTRICT,
 CONSTRAINT ck_transfer_distinct_warehouses CHECK(source_warehouse_id<>destination_warehouse_id),
 CONSTRAINT ck_transfer_status CHECK(status IN ('DRAFT','PENDING_APPROVAL','APPROVED','IN_TRANSIT','PARTIALLY_RECEIVED','RECEIVED','REJECTED','CANCELLED','PARTIALLY_CANCELLED')),
 CONSTRAINT ck_transfer_version CHECK(version>=0), INDEX ix_transfer_source_status(source_warehouse_id,status,created_at,id),
 INDEX ix_transfer_destination_status(destination_warehouse_id,status,created_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE warehouse_transfer_lines (
 id BINARY(16) NOT NULL PRIMARY KEY, transfer_id BINARY(16) NOT NULL, product_id BINARY(16) NOT NULL,
 source_mapping_id BINARY(16) NOT NULL, destination_mapping_id BINARY(16) NOT NULL,
 requested_quantity DECIMAL(19,6) NOT NULL, dispatched_quantity DECIMAL(19,6) NOT NULL DEFAULT 0,
 received_quantity DECIMAL(19,6) NOT NULL DEFAULT 0, cancelled_quantity DECIMAL(19,6) NOT NULL DEFAULT 0,
 in_transit_value DECIMAL(19,6) NOT NULL DEFAULT 0, version BIGINT NOT NULL DEFAULT 0,
 CONSTRAINT uq_transfer_product UNIQUE(transfer_id,product_id), CONSTRAINT uq_transfer_line_identity UNIQUE(id,transfer_id),
 CONSTRAINT fk_transfer_line_header FOREIGN KEY(transfer_id) REFERENCES warehouse_transfers(id) ON DELETE RESTRICT,
 CONSTRAINT fk_transfer_line_product FOREIGN KEY(product_id) REFERENCES products(id) ON DELETE RESTRICT,
 CONSTRAINT fk_transfer_line_source_mapping FOREIGN KEY(source_mapping_id) REFERENCES product_warehouse_mappings(id) ON DELETE RESTRICT,
 CONSTRAINT fk_transfer_line_destination_mapping FOREIGN KEY(destination_mapping_id) REFERENCES product_warehouse_mappings(id) ON DELETE RESTRICT,
 CONSTRAINT ck_transfer_line_quantities CHECK(requested_quantity>0 AND dispatched_quantity>=0 AND received_quantity>=0 AND cancelled_quantity>=0 AND received_quantity<=dispatched_quantity AND dispatched_quantity+cancelled_quantity<=requested_quantity),
 CONSTRAINT ck_transfer_line_value CHECK(in_transit_value>=0), INDEX ix_transfer_line_source(source_mapping_id,transfer_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE warehouse_transfer_reservations (
 id BINARY(16) NOT NULL PRIMARY KEY, transfer_id BINARY(16) NOT NULL, transfer_line_id BINARY(16) NOT NULL,
 mapping_id BINARY(16) NOT NULL, reserved_quantity DECIMAL(19,6) NOT NULL,
 dispatched_quantity DECIMAL(19,6) NOT NULL DEFAULT 0, released_quantity DECIMAL(19,6) NOT NULL DEFAULT 0,
 status VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE', version BIGINT NOT NULL DEFAULT 0,
 created_at TIMESTAMP(6) NOT NULL, CONSTRAINT uq_transfer_reservation_line UNIQUE(transfer_line_id),
 CONSTRAINT fk_transfer_reservation_header FOREIGN KEY(transfer_id) REFERENCES warehouse_transfers(id) ON DELETE RESTRICT,
 CONSTRAINT fk_transfer_reservation_line FOREIGN KEY(transfer_line_id,transfer_id) REFERENCES warehouse_transfer_lines(id,transfer_id) ON DELETE RESTRICT,
 CONSTRAINT fk_transfer_reservation_mapping FOREIGN KEY(mapping_id) REFERENCES product_warehouse_mappings(id) ON DELETE RESTRICT,
 CONSTRAINT ck_transfer_reservation_quantity CHECK(reserved_quantity>0 AND dispatched_quantity>=0 AND released_quantity>=0 AND dispatched_quantity+released_quantity<=reserved_quantity),
 CONSTRAINT ck_transfer_reservation_status CHECK(status IN ('ACTIVE','CLOSED')), INDEX ix_transfer_reservation_active_mapping(status,mapping_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE warehouse_transfer_dispatches (
 id BINARY(16) NOT NULL PRIMARY KEY, transfer_id BINARY(16) NOT NULL, dispatch_number VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 idempotency_key BINARY(16) NOT NULL, request_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 posted_by BINARY(16) NOT NULL, reason VARCHAR(1000) NOT NULL, correlation_id BINARY(16) NOT NULL, posted_at TIMESTAMP(6) NOT NULL,
 CONSTRAINT uq_transfer_dispatch_number UNIQUE(dispatch_number), CONSTRAINT uq_transfer_dispatch_key UNIQUE(idempotency_key),
 CONSTRAINT fk_transfer_dispatch_header FOREIGN KEY(transfer_id) REFERENCES warehouse_transfers(id) ON DELETE RESTRICT,
 CONSTRAINT fk_transfer_dispatch_actor FOREIGN KEY(posted_by) REFERENCES employees(id) ON DELETE RESTRICT,
 INDEX ix_transfer_dispatch_header(transfer_id,posted_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE warehouse_transfer_dispatch_lines (
 id BINARY(16) NOT NULL PRIMARY KEY, dispatch_id BINARY(16) NOT NULL, transfer_line_id BINARY(16) NOT NULL,
 quantity DECIMAL(19,6) NOT NULL, carrying_value DECIMAL(19,6) NOT NULL, stock_movement_id BINARY(16) NULL,
 CONSTRAINT uq_transfer_dispatch_line UNIQUE(dispatch_id,transfer_line_id), CONSTRAINT uq_transfer_dispatch_movement UNIQUE(stock_movement_id),
 CONSTRAINT fk_transfer_dispatch_line_header FOREIGN KEY(dispatch_id) REFERENCES warehouse_transfer_dispatches(id) ON DELETE RESTRICT,
 CONSTRAINT fk_transfer_dispatch_line_transfer FOREIGN KEY(transfer_line_id) REFERENCES warehouse_transfer_lines(id) ON DELETE RESTRICT,
 CONSTRAINT fk_transfer_dispatch_line_movement FOREIGN KEY(stock_movement_id) REFERENCES stock_movements(id) ON DELETE RESTRICT,
 CONSTRAINT ck_transfer_dispatch_quantity CHECK(quantity>0 AND carrying_value>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE warehouse_transfer_receipts (
 id BINARY(16) NOT NULL PRIMARY KEY, transfer_id BINARY(16) NOT NULL, receipt_number VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 idempotency_key BINARY(16) NOT NULL, request_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 received_by BINARY(16) NOT NULL, reason VARCHAR(1000) NOT NULL, correlation_id BINARY(16) NOT NULL, received_at TIMESTAMP(6) NOT NULL,
 CONSTRAINT uq_transfer_receipt_number UNIQUE(receipt_number), CONSTRAINT uq_transfer_receipt_key UNIQUE(idempotency_key),
 CONSTRAINT fk_transfer_receipt_header FOREIGN KEY(transfer_id) REFERENCES warehouse_transfers(id) ON DELETE RESTRICT,
 CONSTRAINT fk_transfer_receipt_actor FOREIGN KEY(received_by) REFERENCES employees(id) ON DELETE RESTRICT,
 INDEX ix_transfer_receipt_header(transfer_id,received_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE warehouse_transfer_receipt_lines (
 id BINARY(16) NOT NULL PRIMARY KEY, receipt_id BINARY(16) NOT NULL, transfer_line_id BINARY(16) NOT NULL,
 quantity DECIMAL(19,6) NOT NULL, carrying_value DECIMAL(19,6) NOT NULL, stock_movement_id BINARY(16) NULL,
 CONSTRAINT uq_transfer_receipt_line UNIQUE(receipt_id,transfer_line_id), CONSTRAINT uq_transfer_receipt_movement UNIQUE(stock_movement_id),
 CONSTRAINT fk_transfer_receipt_line_header FOREIGN KEY(receipt_id) REFERENCES warehouse_transfer_receipts(id) ON DELETE RESTRICT,
 CONSTRAINT fk_transfer_receipt_line_transfer FOREIGN KEY(transfer_line_id) REFERENCES warehouse_transfer_lines(id) ON DELETE RESTRICT,
 CONSTRAINT fk_transfer_receipt_line_movement FOREIGN KEY(stock_movement_id) REFERENCES stock_movements(id) ON DELETE RESTRICT,
 CONSTRAINT ck_transfer_receipt_quantity CHECK(quantity>0 AND carrying_value>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE stock_adjustments (
 id BINARY(16) NOT NULL PRIMARY KEY, idempotency_key BINARY(16) NOT NULL, mapping_id BINARY(16) NOT NULL,
 warehouse_id BINARY(16) NOT NULL, status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 sellable_delta DECIMAL(19,6) NOT NULL, damaged_delta DECIMAL(19,6) NOT NULL, quarantined_delta DECIMAL(19,6) NOT NULL,
 unit_cost DECIMAL(19,6) NULL, expected_balance_version BIGINT NOT NULL, stock_movement_id BINARY(16) NULL,
 maker_employee_id BINARY(16) NOT NULL, reviewer_employee_id BINARY(16) NULL, reason VARCHAR(1000) NOT NULL,
 decision_reason VARCHAR(1000) NULL, correlation_id BINARY(16) NOT NULL, created_at TIMESTAMP(6) NOT NULL,
 decided_at TIMESTAMP(6) NULL, version BIGINT NOT NULL DEFAULT 0,
 CONSTRAINT uq_stock_adjustment_idempotency UNIQUE(idempotency_key), CONSTRAINT uq_stock_adjustment_movement UNIQUE(stock_movement_id),
 CONSTRAINT fk_stock_adjustment_mapping FOREIGN KEY(mapping_id) REFERENCES product_warehouse_mappings(id) ON DELETE RESTRICT,
 CONSTRAINT fk_stock_adjustment_warehouse FOREIGN KEY(warehouse_id) REFERENCES warehouses(id) ON DELETE RESTRICT,
 CONSTRAINT fk_stock_adjustment_movement FOREIGN KEY(stock_movement_id) REFERENCES stock_movements(id) ON DELETE RESTRICT,
 CONSTRAINT fk_stock_adjustment_maker FOREIGN KEY(maker_employee_id) REFERENCES employees(id) ON DELETE RESTRICT,
 CONSTRAINT fk_stock_adjustment_reviewer FOREIGN KEY(reviewer_employee_id) REFERENCES employees(id) ON DELETE RESTRICT,
 CONSTRAINT ck_stock_adjustment_status CHECK(status IN ('PENDING','APPROVED','REJECTED')),
 CONSTRAINT ck_stock_adjustment_change CHECK(sellable_delta<>0 OR damaged_delta<>0 OR quarantined_delta<>0),
 CONSTRAINT ck_stock_adjustment_version CHECK(version>=0), INDEX ix_stock_adjustment_warehouse_status(warehouse_id,status,created_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
