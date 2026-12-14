CREATE TABLE product_warehouse_mappings (
    id BINARY(16) NOT NULL,
    product_id BINARY(16) NOT NULL,
    warehouse_id BINARY(16) NOT NULL,
    lifecycle_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'RESTRICTED',
    lifecycle_reason VARCHAR(1000) NOT NULL,
    low_stock_threshold DECIMAL(19,6) NULL,
    reorder_threshold DECIMAL(19,6) NULL,
    created_by BINARY(16) NOT NULL,
    updated_by BINARY(16) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    version BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uq_product_warehouse_mapping_pair UNIQUE (product_id, warehouse_id),
    CONSTRAINT fk_pwm_product FOREIGN KEY (product_id) REFERENCES products(id) ON DELETE RESTRICT,
    CONSTRAINT fk_pwm_warehouse FOREIGN KEY (warehouse_id) REFERENCES warehouses(id) ON DELETE RESTRICT,
    CONSTRAINT fk_pwm_created_by FOREIGN KEY (created_by) REFERENCES employees(id) ON DELETE RESTRICT,
    CONSTRAINT fk_pwm_updated_by FOREIGN KEY (updated_by) REFERENCES employees(id) ON DELETE RESTRICT,
    CONSTRAINT ck_pwm_status CHECK (lifecycle_status IN ('ENABLED','RESTRICTED','DISABLED')),
    CONSTRAINT ck_pwm_reason CHECK (TRIM(lifecycle_reason) <> ''),
    CONSTRAINT ck_pwm_thresholds_nonnegative CHECK (
        (low_stock_threshold IS NULL OR low_stock_threshold >= 0) AND
        (reorder_threshold IS NULL OR reorder_threshold >= 0)),
    CONSTRAINT ck_pwm_threshold_order CHECK (
        low_stock_threshold IS NULL OR reorder_threshold IS NULL OR low_stock_threshold <= reorder_threshold),
    CONSTRAINT ck_pwm_version CHECK (version >= 0),
    INDEX ix_pwm_warehouse_status_product (warehouse_id, lifecycle_status, product_id, id),
    INDEX ix_pwm_product_status_warehouse (product_id, lifecycle_status, warehouse_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE inventory_balances (
    id BINARY(16) NOT NULL,
    mapping_id BINARY(16) NOT NULL,
    on_hand_quantity DECIMAL(19,6) NOT NULL DEFAULT 0,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    version BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uq_inventory_balance_mapping UNIQUE (mapping_id),
    CONSTRAINT fk_inventory_balance_mapping FOREIGN KEY (mapping_id) REFERENCES product_warehouse_mappings(id) ON DELETE RESTRICT,
    CONSTRAINT ck_inventory_balance_nonnegative CHECK (on_hand_quantity >= 0),
    CONSTRAINT ck_inventory_balance_version CHECK (version >= 0),
    INDEX ix_inventory_balance_quantity (on_hand_quantity, mapping_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
