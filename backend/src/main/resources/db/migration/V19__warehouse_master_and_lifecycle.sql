-- Existing warehouse identity and assignment rows are retained. Legacy rows have no
-- lifecycle or activation evidence, so they begin as never-activated drafts.
ALTER TABLE warehouses
    MODIFY warehouse_code VARCHAR(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL,
    MODIFY name VARCHAR(150) NOT NULL,
    ADD COLUMN warehouse_type VARCHAR(32) NULL AFTER name,
    ADD COLUMN description VARCHAR(1000) NULL AFTER warehouse_type,
    ADD COLUMN address_line_1 VARCHAR(200) NULL AFTER description,
    ADD COLUMN address_line_2 VARCHAR(200) NULL AFTER address_line_1,
    ADD COLUMN city VARCHAR(100) NULL AFTER address_line_2,
    ADD COLUMN state VARCHAR(100) NULL AFTER city,
    ADD COLUMN postal_code VARCHAR(12) NULL AFTER state,
    ADD COLUMN country_code CHAR(2) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'IN' AFTER postal_code,
    ADD COLUMN time_zone VARCHAR(64) NOT NULL DEFAULT 'Asia/Kolkata' AFTER country_code,
    ADD COLUMN contact_name VARCHAR(150) NULL AFTER time_zone,
    ADD COLUMN contact_email VARCHAR(254) NULL AFTER contact_name,
    ADD COLUMN contact_phone VARCHAR(32) NULL AFTER contact_email,
    ADD COLUMN operating_hours JSON NULL AFTER contact_phone,
    ADD COLUMN lifecycle_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DRAFT' AFTER operating_hours,
    ADD COLUMN ever_activated BOOLEAN NOT NULL DEFAULT FALSE AFTER lifecycle_status,
    ADD COLUMN closing_from_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER ever_activated,
    ADD COLUMN suspension_category VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER closing_from_status,
    ADD COLUMN safety_restriction VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER ever_activated,
    ADD COLUMN allow_new_procurement BOOLEAN NOT NULL DEFAULT TRUE AFTER safety_restriction,
    ADD COLUMN allow_new_sales_orders BOOLEAN NOT NULL DEFAULT TRUE AFTER allow_new_procurement,
    ADD COLUMN allow_incoming_transfers BOOLEAN NOT NULL DEFAULT TRUE AFTER allow_new_sales_orders,
    ADD COLUMN allow_outgoing_transfers BOOLEAN NOT NULL DEFAULT TRUE AFTER allow_incoming_transfers,
    ADD COLUMN primary_manager_employee_id BINARY(16) NULL AFTER allow_outgoing_transfers,
    ADD CONSTRAINT fk_warehouses_primary_manager FOREIGN KEY (primary_manager_employee_id) REFERENCES employees(id),
    ADD CONSTRAINT ck_warehouses_type CHECK (warehouse_type IS NULL OR warehouse_type IN ('DISTRIBUTION_CENTER','FULFILMENT_CENTER','CROSS_DOCK','COLD_STORAGE','BULK_STORAGE','RETAIL_BACKROOM','OTHER')),
    ADD CONSTRAINT ck_warehouses_country CHECK (country_code = 'IN'),
    ADD CONSTRAINT ck_warehouses_lifecycle CHECK (lifecycle_status IN ('DRAFT','ACTIVE','SUSPENDED','CLOSING','CLOSED')),
    ADD CONSTRAINT ck_warehouses_ever_activated CHECK (ever_activated = 0 OR lifecycle_status <> 'DRAFT'),
    ADD CONSTRAINT ck_warehouses_closing_from CHECK (closing_from_status IS NULL OR closing_from_status IN ('ACTIVE','SUSPENDED')),
    ADD CONSTRAINT ck_warehouses_safety CHECK (safety_restriction IS NULL OR safety_restriction IN ('ADMINISTRATIVE','TEMPORARY_OPERATIONAL','SAFETY')),
    ADD CONSTRAINT ck_warehouses_suspension CHECK (suspension_category IS NULL OR suspension_category IN ('ADMINISTRATIVE','TEMPORARY_OPERATIONAL','SAFETY')),
    ADD INDEX ix_warehouses_lifecycle_type (lifecycle_status, warehouse_type, id),
    ADD INDEX ix_warehouses_location (state, city, postal_code, id),
    ADD INDEX ix_warehouses_primary_manager (primary_manager_employee_id);

CREATE TABLE warehouse_code_allocator (
    allocator_key VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    next_value BIGINT NOT NULL,
    PRIMARY KEY (allocator_key),
    CONSTRAINT ck_warehouse_allocator_value CHECK (next_value > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
INSERT INTO warehouse_code_allocator(allocator_key,next_value) VALUES ('WAREHOUSE',1);

CREATE TABLE warehouse_organization_lock (
    lock_key VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    lock_version BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (lock_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
INSERT INTO warehouse_organization_lock(lock_key) VALUES ('LIFECYCLE');

CREATE TABLE warehouse_history (
    id BINARY(16) NOT NULL,
    warehouse_id BINARY(16) NOT NULL,
    event_type VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_employee_id BINARY(16) NOT NULL,
    authorization_context VARCHAR(160) NOT NULL,
    reason VARCHAR(1000) NULL,
    before_values JSON NULL,
    after_values JSON NULL,
    occurred_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_warehouse_history_warehouse FOREIGN KEY (warehouse_id) REFERENCES warehouses(id),
    CONSTRAINT fk_warehouse_history_actor FOREIGN KEY (actor_employee_id) REFERENCES employees(id),
    INDEX ix_warehouse_history_resource (warehouse_id, occurred_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
