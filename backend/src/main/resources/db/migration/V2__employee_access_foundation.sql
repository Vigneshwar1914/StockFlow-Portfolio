CREATE TABLE employees (
    id BINARY(16) NOT NULL,
    employee_code VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL,
    email VARCHAR(254) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL,
    first_name VARCHAR(100) NOT NULL,
    last_name VARCHAR(100) NULL,
    phone VARCHAR(32) NULL,
    designation VARCHAR(100) NULL,
    lifecycle_status VARCHAR(24) NOT NULL,
    account_locked BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    version BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uq_employees_employee_code UNIQUE (employee_code),
    CONSTRAINT uq_employees_email UNIQUE (email),
    CONSTRAINT ck_employees_code_canonical CHECK (employee_code = UPPER(TRIM(employee_code)) AND employee_code <> ''),
    CONSTRAINT ck_employees_email_canonical CHECK (email = LOWER(TRIM(email)) AND email <> ''),
    CONSTRAINT ck_employees_email_shape CHECK (email REGEXP '^[^ @]+@[^ @]+[.][^ @]+$'),
    CONSTRAINT ck_employees_first_name CHECK (TRIM(first_name) <> ''),
    CONSTRAINT ck_employees_lifecycle CHECK (lifecycle_status IN ('PENDING_ACTIVATION', 'ACTIVE', 'DEACTIVATED')),
    CONSTRAINT ck_employees_account_locked CHECK (account_locked IN (0, 1)),
    INDEX ix_employees_lifecycle (lifecycle_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE roles (
    role_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scope_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    read_only BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (role_code),
    CONSTRAINT ck_roles_predefined CHECK (role_code IN ('SUPER_ADMIN', 'INVENTORY_MANAGER', 'PROCUREMENT_MANAGER', 'WAREHOUSE_STAFF', 'SALES_MANAGER', 'AUDITOR')),
    CONSTRAINT ck_roles_scope CHECK ((role_code = 'SUPER_ADMIN' AND scope_type = 'ORGANIZATION' AND read_only = 0) OR (role_code <> 'SUPER_ADMIN' AND scope_type = 'WAREHOUSE' AND ((role_code = 'AUDITOR' AND read_only = 1) OR (role_code <> 'AUDITOR' AND read_only = 0))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO roles (role_code, scope_type, read_only) VALUES
    ('SUPER_ADMIN', 'ORGANIZATION', FALSE),
    ('INVENTORY_MANAGER', 'WAREHOUSE', FALSE),
    ('PROCUREMENT_MANAGER', 'WAREHOUSE', FALSE),
    ('WAREHOUSE_STAFF', 'WAREHOUSE', FALSE),
    ('SALES_MANAGER', 'WAREHOUSE', FALSE),
    ('AUDITOR', 'WAREHOUSE', TRUE);

CREATE TABLE warehouses (
    id BINARY(16) NOT NULL,
    warehouse_code VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL,
    name VARCHAR(120) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    version BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uq_warehouses_code UNIQUE (warehouse_code),
    CONSTRAINT ck_warehouses_code CHECK (warehouse_code = UPPER(TRIM(warehouse_code)) AND warehouse_code <> ''),
    CONSTRAINT ck_warehouses_name CHECK (TRIM(name) <> '')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE employee_warehouse_assignments (
    id BINARY(16) NOT NULL,
    employee_id BINARY(16) NOT NULL,
    warehouse_id BINARY(16) NOT NULL,
    assigned_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    revoked_at TIMESTAMP(6) NULL,
    assigned_by BINARY(16) NULL,
    revoked_by BINARY(16) NULL,
    active_marker TINYINT GENERATED ALWAYS AS (IF(revoked_at IS NULL, 1, NULL)) STORED,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    version BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uq_employee_warehouse_active UNIQUE (employee_id, warehouse_id, active_marker),
    CONSTRAINT uq_employee_warehouse_identity UNIQUE (employee_id, id),
    CONSTRAINT fk_ewa_employee FOREIGN KEY (employee_id) REFERENCES employees (id),
    CONSTRAINT fk_ewa_warehouse FOREIGN KEY (warehouse_id) REFERENCES warehouses (id),
    CONSTRAINT fk_ewa_assigned_by FOREIGN KEY (assigned_by) REFERENCES employees (id),
    CONSTRAINT fk_ewa_revoked_by FOREIGN KEY (revoked_by) REFERENCES employees (id),
    CONSTRAINT ck_ewa_revocation CHECK (revoked_at IS NULL OR revoked_at >= assigned_at),
    INDEX ix_ewa_warehouse_active (warehouse_id, active_marker)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE employee_role_assignments (
    id BINARY(16) NOT NULL,
    employee_id BINARY(16) NOT NULL,
    role_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    warehouse_assignment_id BINARY(16) NULL,
    assigned_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    revoked_at TIMESTAMP(6) NULL,
    assigned_by BINARY(16) NULL,
    revoked_by BINARY(16) NULL,
    active_scope VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin GENERATED ALWAYS AS (COALESCE(HEX(warehouse_assignment_id), 'ORGANIZATION')) STORED,
    active_marker TINYINT GENERATED ALWAYS AS (IF(revoked_at IS NULL, 1, NULL)) STORED,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    version BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uq_employee_role_active UNIQUE (employee_id, role_code, active_scope, active_marker),
    CONSTRAINT fk_era_employee FOREIGN KEY (employee_id) REFERENCES employees (id),
    CONSTRAINT fk_era_role FOREIGN KEY (role_code) REFERENCES roles (role_code),
    CONSTRAINT fk_era_warehouse_assignment FOREIGN KEY (employee_id, warehouse_assignment_id) REFERENCES employee_warehouse_assignments (employee_id, id),
    CONSTRAINT fk_era_assigned_by FOREIGN KEY (assigned_by) REFERENCES employees (id),
    CONSTRAINT fk_era_revoked_by FOREIGN KEY (revoked_by) REFERENCES employees (id),
    CONSTRAINT ck_era_scope CHECK ((role_code = 'SUPER_ADMIN' AND warehouse_assignment_id IS NULL) OR (role_code <> 'SUPER_ADMIN' AND warehouse_assignment_id IS NOT NULL)),
    CONSTRAINT ck_era_revocation CHECK (revoked_at IS NULL OR revoked_at >= assigned_at),
    INDEX ix_era_employee_active (employee_id, active_marker),
    INDEX ix_era_warehouse_scope (warehouse_assignment_id, active_marker)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
