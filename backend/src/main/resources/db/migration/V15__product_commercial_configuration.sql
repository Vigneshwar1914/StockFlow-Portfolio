ALTER TABLE products
    ADD COLUMN purchase_reference_cost DECIMAL(19,6) NULL,
    ADD COLUMN standard_selling_price DECIMAL(19,6) NULL,
    ADD COLUMN price_currency CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'INR',
    ADD COLUMN price_basis VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'TAX_EXCLUSIVE',
    ADD COLUMN tax_treatment VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'UNCONFIGURED',
    ADD COLUMN gst_rate DECIMAL(7,4) NULL,
    ADD COLUMN hsn_code VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN primary_barcode VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN primary_barcode_type VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD CONSTRAINT uq_products_primary_barcode UNIQUE (primary_barcode),
    ADD CONSTRAINT ck_products_commercial_prices CHECK (
        (purchase_reference_cost IS NULL OR purchase_reference_cost >= 0) AND
        (standard_selling_price IS NULL OR standard_selling_price > 0)),
    ADD CONSTRAINT ck_products_price_currency CHECK (price_currency = 'INR'),
    ADD CONSTRAINT ck_products_price_basis CHECK (price_basis = 'TAX_EXCLUSIVE'),
    ADD CONSTRAINT ck_products_tax_treatment CHECK (tax_treatment IN ('UNCONFIGURED','TAXABLE','NIL_RATED','EXEMPT')),
    ADD CONSTRAINT ck_products_tax_configuration CHECK (
        (tax_treatment = 'UNCONFIGURED' AND gst_rate IS NULL AND hsn_code IS NULL) OR
        (tax_treatment = 'TAXABLE' AND gst_rate IS NOT NULL AND gst_rate > 0 AND (hsn_code IS NULL OR hsn_code REGEXP '^[0-9]{4}([0-9]{2})?([0-9]{2})?$')) OR
        (tax_treatment IN ('NIL_RATED','EXEMPT') AND gst_rate IS NOT NULL AND gst_rate = 0 AND (hsn_code IS NULL OR hsn_code REGEXP '^[0-9]{4}([0-9]{2})?([0-9]{2})?$'))),
    ADD CONSTRAINT ck_products_barcode_pair CHECK (
        (primary_barcode IS NULL AND primary_barcode_type IS NULL) OR
        (primary_barcode IS NOT NULL AND primary_barcode_type IS NOT NULL AND primary_barcode_type IN ('GTIN','INTERNAL'))),
    ADD CONSTRAINT ck_products_barcode_format CHECK (
        primary_barcode IS NULL OR
        (primary_barcode_type = 'GTIN' AND primary_barcode REGEXP '^[0-9]{8}$|^[0-9]{12,14}$') OR
        (primary_barcode_type = 'INTERNAL' AND primary_barcode REGEXP '^[A-Za-z0-9._/-]{1,64}$'));

CREATE TABLE product_price_history (
    id BINARY(16) NOT NULL PRIMARY KEY,
    product_id BINARY(16) NOT NULL,
    price_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    previous_value DECIMAL(19,6) NULL,
    new_value DECIMAL(19,6) NULL,
    currency CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_employee_id BINARY(16) NOT NULL,
    reason VARCHAR(2000) NOT NULL,
    effective_at TIMESTAMP(6) NOT NULL,
    configuration_version BIGINT NOT NULL,
    correlation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    CONSTRAINT fk_product_price_history_product FOREIGN KEY (product_id) REFERENCES products(id) ON DELETE RESTRICT,
    CONSTRAINT fk_product_price_history_actor FOREIGN KEY (actor_employee_id) REFERENCES employees(id) ON DELETE RESTRICT,
    CONSTRAINT ck_product_price_history_type CHECK (price_type IN ('PURCHASE_REFERENCE_COST','STANDARD_SELLING_PRICE')),
    CONSTRAINT ck_product_price_history_value CHECK (new_value IS NULL OR (new_value >= 0 AND (price_type <> 'STANDARD_SELLING_PRICE' OR new_value > 0))),
    CONSTRAINT ck_product_price_history_currency CHECK (currency = 'INR'),
    INDEX ix_product_price_history_product_time (product_id, effective_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE product_unit_conversions (
    id BINARY(16) NOT NULL PRIMARY KEY,
    product_id BINARY(16) NOT NULL,
    alternative_unit_code VARCHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    conversion_factor DECIMAL(19,6) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uq_product_unit_conversion UNIQUE (product_id, alternative_unit_code),
    CONSTRAINT fk_product_unit_conversion_product FOREIGN KEY (product_id) REFERENCES products(id) ON DELETE RESTRICT,
    CONSTRAINT fk_product_unit_conversion_unit FOREIGN KEY (alternative_unit_code) REFERENCES units_of_measure(unit_code) ON DELETE RESTRICT,
    CONSTRAINT ck_product_unit_conversion_factor CHECK (conversion_factor > 0),
    CONSTRAINT ck_product_unit_conversion_version CHECK (version >= 0),
    INDEX ix_product_unit_conversion_product_enabled (product_id, enabled, alternative_unit_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE product_configuration_history (
    id BINARY(16) NOT NULL PRIMARY KEY,
    product_id BINARY(16) NOT NULL,
    configuration_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    configuration_id BINARY(16) NULL,
    previous_values JSON NULL,
    new_values JSON NOT NULL,
    actor_employee_id BINARY(16) NOT NULL,
    reason VARCHAR(2000) NOT NULL,
    effective_at TIMESTAMP(6) NOT NULL,
    configuration_version BIGINT NOT NULL,
    correlation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    CONSTRAINT fk_product_configuration_history_product FOREIGN KEY (product_id) REFERENCES products(id) ON DELETE RESTRICT,
    CONSTRAINT fk_product_configuration_history_actor FOREIGN KEY (actor_employee_id) REFERENCES employees(id) ON DELETE RESTRICT,
    CONSTRAINT ck_product_configuration_history_type CHECK (configuration_type IN ('BARCODE','CONVERSION','TAX')),
    INDEX ix_product_configuration_history_product_time (product_id, effective_at, id),
    INDEX ix_product_configuration_history_type_id (configuration_type, configuration_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
