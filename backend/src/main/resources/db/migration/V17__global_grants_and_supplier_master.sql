-- Global business capabilities are explicit grants. They never derive from warehouse assignments.
CREATE TABLE global_capabilities (
    capability_code VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    description VARCHAR(200) NOT NULL,
    CONSTRAINT ck_global_capability_code CHECK (capability_code IN
      ('CATEGORY_MANAGE','PRODUCT_MANAGE','BARCODE_CONVERSION_MANAGE','SELLING_PRICE_READ',
       'SELLING_PRICE_MANAGE','PURCHASE_COST_READ','PURCHASE_COST_MANAGE','SUPPLIER_MANAGE',
       'CATALOGUE_READ','COMMERCIAL_READ'))
) ENGINE=InnoDB;

INSERT INTO global_capabilities(capability_code,description) VALUES
 ('CATEGORY_MANAGE','Manage organization-wide categories'),
 ('PRODUCT_MANAGE','Manage organization-wide product master'),
 ('BARCODE_CONVERSION_MANAGE','Manage product barcodes and unit conversions'),
 ('SELLING_PRICE_READ','View selling prices'),
 ('SELLING_PRICE_MANAGE','Manage and view selling prices'),
 ('PURCHASE_COST_READ','View purchase reference costs'),
 ('PURCHASE_COST_MANAGE','Manage and view purchase reference costs'),
 ('SUPPLIER_MANAGE','Manage organization-wide suppliers'),
 ('CATALOGUE_READ','Read approved catalogue information'),
 ('COMMERCIAL_READ','Read approved commercial information');

CREATE TABLE global_role_capabilities (
    role_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    capability_code VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY(role_code,capability_code),
    CONSTRAINT fk_grc_role FOREIGN KEY(role_code) REFERENCES roles(role_code),
    CONSTRAINT fk_grc_capability FOREIGN KEY(capability_code) REFERENCES global_capabilities(capability_code),
    CONSTRAINT ck_grc_compatible_role CHECK (role_code IN ('INVENTORY_MANAGER','PROCUREMENT_MANAGER','SALES_MANAGER','AUDITOR'))
) ENGINE=InnoDB;

INSERT INTO global_role_capabilities(role_code,capability_code) VALUES
 ('INVENTORY_MANAGER','CATEGORY_MANAGE'),('INVENTORY_MANAGER','PRODUCT_MANAGE'),
 ('INVENTORY_MANAGER','BARCODE_CONVERSION_MANAGE'),('INVENTORY_MANAGER','SELLING_PRICE_READ'),
 ('PROCUREMENT_MANAGER','SUPPLIER_MANAGE'),('PROCUREMENT_MANAGER','PURCHASE_COST_READ'),('PROCUREMENT_MANAGER','PURCHASE_COST_MANAGE'),
 ('SALES_MANAGER','SELLING_PRICE_READ'),('SALES_MANAGER','SELLING_PRICE_MANAGE'),
 ('AUDITOR','CATALOGUE_READ'),('AUDITOR','COMMERCIAL_READ');

CREATE TABLE employee_global_grants (
    id BINARY(16) NOT NULL PRIMARY KEY,
    employee_id BINARY(16) NOT NULL,
    role_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    granted_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    revoked_at TIMESTAMP(6) NULL,
    granted_by BINARY(16) NOT NULL,
    revoked_by BINARY(16) NULL,
    active_marker TINYINT GENERATED ALWAYS AS (IF(revoked_at IS NULL,1,NULL)) STORED,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_employee_global_role_active UNIQUE(employee_id,role_code,active_marker),
    CONSTRAINT fk_e_global_employee FOREIGN KEY(employee_id) REFERENCES employees(id),
    CONSTRAINT fk_e_global_role FOREIGN KEY(role_code) REFERENCES roles(role_code),
    CONSTRAINT fk_e_global_granted_by FOREIGN KEY(granted_by) REFERENCES employees(id),
    CONSTRAINT fk_e_global_revoked_by FOREIGN KEY(revoked_by) REFERENCES employees(id),
    CONSTRAINT ck_e_global_role CHECK(role_code IN ('INVENTORY_MANAGER','PROCUREMENT_MANAGER','SALES_MANAGER','AUDITOR')),
    CONSTRAINT ck_e_global_revocation CHECK(revoked_at IS NULL OR revoked_at>=granted_at),
    INDEX ix_e_global_employee_active(employee_id,active_marker)
) ENGINE=InnoDB;

CREATE TABLE global_grant_audit (
    id BINARY(16) NOT NULL PRIMARY KEY,
    grant_id BINARY(16) NOT NULL,
    employee_id BINARY(16) NOT NULL,
    role_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    action VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_employee_id BINARY(16) NOT NULL,
    reason VARCHAR(1000) NOT NULL,
    occurred_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_gga_grant FOREIGN KEY(grant_id) REFERENCES employee_global_grants(id),
    CONSTRAINT fk_gga_employee FOREIGN KEY(employee_id) REFERENCES employees(id),
    CONSTRAINT fk_gga_actor FOREIGN KEY(actor_employee_id) REFERENCES employees(id),
    CONSTRAINT ck_gga_action CHECK(action IN ('GRANTED','REVOKED')),
    INDEX ix_gga_employee_time(employee_id,occurred_at,id)
) ENGINE=InnoDB;

-- This single row coordinates code allocation and supplier/contact/address/lifecycle locks.
CREATE TABLE supplier_catalogue_guard (
    guard_id TINYINT NOT NULL PRIMARY KEY,
    next_code BIGINT NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_supplier_guard_singleton CHECK(guard_id=1),
    CONSTRAINT ck_supplier_code_sequence CHECK(next_code>=0)
) ENGINE=InnoDB;
INSERT INTO supplier_catalogue_guard(guard_id,next_code) VALUES(1,0);

CREATE TABLE suppliers (
    id BINARY(16) NOT NULL PRIMARY KEY,
    supplier_code VARCHAR(50) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    legal_name VARCHAR(200) NULL,
    trading_name VARCHAR(200) NULL,
    supplier_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    gst_registration_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'UNCONFIGURED',
    gstin VARCHAR(15) CHARACTER SET ascii COLLATE ascii_bin NULL,
    description VARCHAR(2000) NULL,
    payment_term_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL,
    credit_days INT NULL,
    lead_time_days INT NULL,
    minimum_order_value DECIMAL(19,2) NULL,
    internal_notes VARCHAR(2000) NULL,
    lifecycle_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DRAFT',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_suppliers_code UNIQUE(supplier_code),
    CONSTRAINT uq_suppliers_gstin UNIQUE(gstin),
    CONSTRAINT ck_suppliers_code CHECK(supplier_code REGEXP '^SUP-[0-9]{6,}$'),
    CONSTRAINT ck_suppliers_legal_name CHECK(legal_name IS NULL OR TRIM(legal_name)<>''),
    CONSTRAINT ck_suppliers_type CHECK(supplier_type IS NULL OR supplier_type IN ('MANUFACTURER','DISTRIBUTOR','WHOLESALER','SERVICE_PROVIDER','OTHER')),
    CONSTRAINT ck_suppliers_gst_status CHECK(gst_registration_status IN ('UNCONFIGURED','REGISTERED','UNREGISTERED')),
    CONSTRAINT ck_suppliers_gstin_state CHECK((gst_registration_status='REGISTERED' AND gstin IS NOT NULL) OR (gst_registration_status='UNREGISTERED' AND gstin IS NULL) OR (gst_registration_status='UNCONFIGURED' AND gstin IS NULL AND lifecycle_status='DRAFT')),
    CONSTRAINT ck_suppliers_description CHECK(description IS NULL OR CHAR_LENGTH(description)<=2000),
    CONSTRAINT ck_suppliers_notes CHECK(internal_notes IS NULL OR CHAR_LENGTH(internal_notes)<=2000),
    CONSTRAINT ck_suppliers_payment CHECK((payment_term_type IS NULL AND credit_days IS NULL) OR (payment_term_type IN ('ADVANCE','IMMEDIATE') AND credit_days IS NULL) OR (payment_term_type='CREDIT' AND credit_days>0)),
    CONSTRAINT ck_suppliers_lead_time CHECK(lead_time_days IS NULL OR lead_time_days>=0),
    CONSTRAINT ck_suppliers_minimum_order CHECK(minimum_order_value IS NULL OR minimum_order_value>=0),
    CONSTRAINT ck_suppliers_lifecycle CHECK(lifecycle_status IN ('DRAFT','PENDING_APPROVAL','ACTIVE','SUSPENDED','ARCHIVED')),
    CONSTRAINT ck_suppliers_version CHECK(version>=0),
    INDEX ix_suppliers_lifecycle_name(lifecycle_status,legal_name,id),
    INDEX ix_suppliers_type_status(supplier_type,lifecycle_status,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE supplier_contacts (
    id BINARY(16) NOT NULL PRIMARY KEY,
    supplier_id BINARY(16) NOT NULL,
    contact_name VARCHAR(200) NOT NULL,
    designation VARCHAR(120) NULL,
    email VARCHAR(254) NULL,
    phone VARCHAR(32) NULL,
    is_primary BOOLEAN NOT NULL DEFAULT FALSE,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    version BIGINT NOT NULL DEFAULT 0,
    active_primary_marker TINYINT GENERATED ALWAYS AS (IF(active AND is_primary,1,NULL)) STORED,
    CONSTRAINT fk_supplier_contacts_supplier FOREIGN KEY(supplier_id) REFERENCES suppliers(id) ON DELETE RESTRICT,
    CONSTRAINT uq_supplier_contact_primary UNIQUE(supplier_id,active_primary_marker),
    CONSTRAINT ck_supplier_contact_name CHECK(TRIM(contact_name)<>''),
    CONSTRAINT ck_supplier_contact_channel CHECK(email IS NOT NULL OR phone IS NOT NULL),
    INDEX ix_supplier_contacts_supplier(supplier_id,active,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE supplier_addresses (
    id BINARY(16) NOT NULL PRIMARY KEY,
    supplier_id BINARY(16) NOT NULL,
    address_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    address_line1 VARCHAR(200) NOT NULL,
    address_line2 VARCHAR(200) NULL,
    city VARCHAR(120) NOT NULL,
    state VARCHAR(120) NOT NULL,
    postal_code VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    country_code CHAR(2) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'IN',
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    version BIGINT NOT NULL DEFAULT 0,
    active_default_marker TINYINT GENERATED ALWAYS AS (IF(active AND is_default,1,NULL)) STORED,
    CONSTRAINT fk_supplier_addresses_supplier FOREIGN KEY(supplier_id) REFERENCES suppliers(id) ON DELETE RESTRICT,
    CONSTRAINT ck_supplier_address_type CHECK(address_type IN ('REGISTERED','BILLING','DISPATCH')),
    CONSTRAINT ck_supplier_address_text CHECK(TRIM(address_line1)<>'' AND TRIM(city)<>'' AND TRIM(state)<>'' AND TRIM(postal_code)<>''),
    CONSTRAINT ck_supplier_address_country CHECK(country_code='IN'),
    CONSTRAINT uq_supplier_default_address UNIQUE(supplier_id,address_type,active_default_marker),
    INDEX ix_supplier_addresses_supplier(supplier_id,address_type,active,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE supplier_approval_history (
    id BINARY(16) NOT NULL PRIMARY KEY,
    supplier_id BINARY(16) NOT NULL,
    submitted_version BIGINT NOT NULL,
    maker_employee_id BINARY(16) NOT NULL,
    reviewer_employee_id BINARY(16) NULL,
    decision VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason VARCHAR(2000) NULL,
    occurred_at TIMESTAMP(6) NOT NULL,
    snapshot JSON NOT NULL,
    CONSTRAINT fk_supplier_approval_supplier FOREIGN KEY(supplier_id) REFERENCES suppliers(id) ON DELETE RESTRICT,
    CONSTRAINT fk_supplier_approval_maker FOREIGN KEY(maker_employee_id) REFERENCES employees(id),
    CONSTRAINT fk_supplier_approval_reviewer FOREIGN KEY(reviewer_employee_id) REFERENCES employees(id),
    CONSTRAINT ck_supplier_approval_decision CHECK(decision IN ('SUBMITTED','APPROVED','REJECTED','RETURNED','WITHDRAWN')),
    INDEX ix_supplier_approval_history(supplier_id,occurred_at,id)
) ENGINE=InnoDB;

CREATE TABLE supplier_amendments (
    id BINARY(16) NOT NULL PRIMARY KEY,
    supplier_id BINARY(16) NOT NULL,
    base_version BIGINT NOT NULL,
    maker_employee_id BINARY(16) NOT NULL,
    reviewer_employee_id BINARY(16) NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    proposed_values JSON NOT NULL,
    reason VARCHAR(2000) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    decided_at TIMESTAMP(6) NULL,
    decision_reason VARCHAR(2000) NULL,
    CONSTRAINT fk_supplier_amendment_supplier FOREIGN KEY(supplier_id) REFERENCES suppliers(id) ON DELETE RESTRICT,
    CONSTRAINT fk_supplier_amendment_maker FOREIGN KEY(maker_employee_id) REFERENCES employees(id),
    CONSTRAINT fk_supplier_amendment_reviewer FOREIGN KEY(reviewer_employee_id) REFERENCES employees(id),
    CONSTRAINT ck_supplier_amendment_status CHECK(status IN ('PENDING','APPROVED','REJECTED','WITHDRAWN')),
    INDEX ix_supplier_amendment_supplier(supplier_id,status,created_at,id)
) ENGINE=InnoDB;

CREATE TABLE supplier_amendment_history (
    id BINARY(16) NOT NULL PRIMARY KEY,
    amendment_id BINARY(16) NOT NULL,
    supplier_id BINARY(16) NOT NULL,
    actor_employee_id BINARY(16) NOT NULL,
    action VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    before_values JSON NULL,
    after_values JSON NULL,
    reason VARCHAR(2000) NOT NULL,
    occurred_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_supplier_amend_history_amendment FOREIGN KEY(amendment_id) REFERENCES supplier_amendments(id),
    CONSTRAINT fk_supplier_amend_history_supplier FOREIGN KEY(supplier_id) REFERENCES suppliers(id),
    CONSTRAINT fk_supplier_amend_history_actor FOREIGN KEY(actor_employee_id) REFERENCES employees(id),
    INDEX ix_supplier_amend_history_supplier(supplier_id,occurred_at,id)
) ENGINE=InnoDB;
