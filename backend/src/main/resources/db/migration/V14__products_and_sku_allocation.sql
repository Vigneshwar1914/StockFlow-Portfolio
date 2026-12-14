CREATE TABLE product_sku_allocation (
    allocation_id TINYINT NOT NULL PRIMARY KEY,
    next_value DECIMAL(30, 0) NOT NULL DEFAULT 0,
    CONSTRAINT ck_product_sku_allocation_singleton CHECK (allocation_id = 1),
    CONSTRAINT ck_product_sku_allocation_nonnegative CHECK (next_value >= 0)
) ENGINE=InnoDB;

INSERT INTO product_sku_allocation (allocation_id, next_value) VALUES (1, 0);

CREATE TABLE products (
    id BINARY(16) NOT NULL,
    sku VARCHAR(50) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    product_name VARCHAR(200) NOT NULL,
    category_id BINARY(16) NULL,
    base_unit_code VARCHAR(3) CHARACTER SET ascii COLLATE ascii_bin NULL,
    description VARCHAR(2000) NULL,
    brand VARCHAR(120) NULL,
    manufacturer VARCHAR(120) NULL,
    model_number VARCHAR(120) NULL,
    lifecycle_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DRAFT',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    version BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uq_products_sku UNIQUE (sku),
    CONSTRAINT fk_products_category FOREIGN KEY (category_id) REFERENCES categories(id) ON DELETE RESTRICT,
    CONSTRAINT fk_products_base_unit FOREIGN KEY (base_unit_code) REFERENCES units_of_measure(unit_code) ON DELETE RESTRICT,
    CONSTRAINT ck_products_sku CHECK (sku REGEXP '^[A-Z0-9_-]{1,50}$'),
    CONSTRAINT ck_products_name CHECK (TRIM(product_name) <> ''),
    CONSTRAINT ck_products_description_length CHECK (description IS NULL OR CHAR_LENGTH(description) <= 2000),
    CONSTRAINT ck_products_brand_length CHECK (brand IS NULL OR CHAR_LENGTH(brand) <= 120),
    CONSTRAINT ck_products_manufacturer_length CHECK (manufacturer IS NULL OR CHAR_LENGTH(manufacturer) <= 120),
    CONSTRAINT ck_products_model_length CHECK (model_number IS NULL OR CHAR_LENGTH(model_number) <= 120),
    CONSTRAINT ck_products_status CHECK (lifecycle_status IN ('DRAFT', 'ACTIVE', 'INACTIVE', 'ARCHIVED')),
    CONSTRAINT ck_products_version CHECK (version >= 0),
    INDEX ix_products_category_status_sku (category_id, lifecycle_status, sku, id),
    INDEX ix_products_unit_status_sku (base_unit_code, lifecycle_status, sku, id),
    INDEX ix_products_status_name (lifecycle_status, product_name, id),
    INDEX ix_products_brand_name (brand, product_name, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
