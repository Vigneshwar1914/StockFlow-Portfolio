CREATE TABLE categories (
    id BINARY(16) NOT NULL,
    category_code VARCHAR(50) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(120) NOT NULL,
    normalized_name VARCHAR(120) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs
        GENERATED ALWAYS AS (LOWER(TRIM(name))) STORED,
    description VARCHAR(1000) NULL,
    parent_id BINARY(16) NULL,
    parent_scope VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin
        GENERATED ALWAYS AS (COALESCE(HEX(parent_id), 'ROOT')) STORED,
    lifecycle_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    version BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uq_categories_code UNIQUE (category_code),
    CONSTRAINT uq_categories_sibling_name UNIQUE (parent_scope, normalized_name),
    CONSTRAINT fk_categories_parent FOREIGN KEY (parent_id) REFERENCES categories(id),
    CONSTRAINT ck_categories_code CHECK (category_code REGEXP '^[A-Z0-9_-]{1,50}$'),
    CONSTRAINT ck_categories_name CHECK (TRIM(name) <> ''),
    CONSTRAINT ck_categories_parent CHECK (parent_id IS NULL OR parent_id <> id),
    CONSTRAINT ck_categories_status CHECK (lifecycle_status IN ('ACTIVE', 'INACTIVE', 'ARCHIVED')),
    CONSTRAINT ck_categories_version CHECK (version >= 0),
    INDEX ix_categories_parent_status_name (parent_id, lifecycle_status, normalized_name, id),
    INDEX ix_categories_status_name (lifecycle_status, normalized_name, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE category_hierarchy_guard (
    guard_id TINYINT NOT NULL PRIMARY KEY,
    CONSTRAINT ck_category_hierarchy_guard_singleton CHECK (guard_id = 1)
) ENGINE=InnoDB;

INSERT INTO category_hierarchy_guard (guard_id) VALUES (1);

CREATE TABLE units_of_measure (
    unit_code VARCHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    display_name VARCHAR(32) NOT NULL,
    quantity_classification VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (unit_code),
    CONSTRAINT ck_units_code CHECK (unit_code REGEXP '^[A-Z]{1,3}$'),
    CONSTRAINT ck_units_name CHECK (TRIM(display_name) <> ''),
    CONSTRAINT ck_units_classification CHECK (quantity_classification IN ('WHOLE', 'DECIMAL'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO units_of_measure (unit_code, display_name, quantity_classification) VALUES
    ('PCS', 'Pieces', 'WHOLE'),
    ('BOX', 'Box', 'WHOLE'),
    ('CTN', 'Carton', 'WHOLE'),
    ('PK', 'Pack', 'WHOLE'),
    ('SET', 'Set', 'WHOLE'),
    ('PR', 'Pair', 'WHOLE'),
    ('KG', 'Kilogram', 'DECIMAL'),
    ('G', 'Gram', 'DECIMAL'),
    ('L', 'Litre', 'DECIMAL'),
    ('ML', 'Millilitre', 'DECIMAL'),
    ('M', 'Metre', 'DECIMAL');

CREATE TABLE business_audit_events (
    id BINARY(16) NOT NULL PRIMARY KEY,
    occurred_at TIMESTAMP(6) NOT NULL,
    actor_employee_id BINARY(16) NOT NULL,
    authorization_context VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    resource_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    resource_id BINARY(16) NOT NULL,
    action VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    before_values JSON NULL,
    after_values JSON NULL,
    reason TEXT NULL,
    correlation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    CONSTRAINT fk_business_audit_actor FOREIGN KEY (actor_employee_id) REFERENCES employees(id),
    CONSTRAINT ck_business_audit_action CHECK (TRIM(action) <> ''),
    INDEX ix_business_audit_resource_time (resource_type, resource_id, occurred_at, id),
    INDEX ix_business_audit_actor_time (actor_employee_id, occurred_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
