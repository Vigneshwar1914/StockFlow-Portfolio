-- Supplier offers pin the exact product conversion revision used by their commercial terms.
ALTER TABLE product_unit_conversions
    ADD CONSTRAINT uq_product_conversion_identity UNIQUE(id, product_id);

CREATE TABLE supplier_offers (
    id BINARY(16) NOT NULL PRIMARY KEY,
    supplier_id BINARY(16) NOT NULL,
    product_id BINARY(16) NOT NULL,
    purchase_unit_code VARCHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    conversion_id BINARY(16) NULL,
    conversion_version BIGINT NULL,
    conversion_factor_snapshot DECIMAL(19,6) NOT NULL,
    supplier_product_code VARCHAR(100) NULL,
    supplier_product_description VARCHAR(1000) NULL,
    minimum_order_quantity DECIMAL(19,6) NOT NULL,
    order_increment DECIMAL(19,6) NOT NULL,
    lead_time_days INT NULL,
    lifecycle_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'INACTIVE',
    lifecycle_reason VARCHAR(1000) NULL,
    current_quotation_id BINARY(16) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_supplier_offer_unit UNIQUE(supplier_id, product_id, purchase_unit_code),
    CONSTRAINT uq_supplier_offer_product_identity UNIQUE(id, product_id),
    CONSTRAINT fk_supplier_offer_supplier FOREIGN KEY(supplier_id) REFERENCES suppliers(id) ON DELETE RESTRICT,
    CONSTRAINT fk_supplier_offer_product FOREIGN KEY(product_id) REFERENCES products(id) ON DELETE RESTRICT,
    CONSTRAINT fk_supplier_offer_unit FOREIGN KEY(purchase_unit_code) REFERENCES units_of_measure(unit_code) ON DELETE RESTRICT,
    CONSTRAINT fk_supplier_offer_conversion FOREIGN KEY(conversion_id, product_id) REFERENCES product_unit_conversions(id, product_id) ON DELETE RESTRICT,
    CONSTRAINT ck_supplier_offer_conversion CHECK((conversion_id IS NULL AND conversion_version IS NULL) OR (conversion_id IS NOT NULL AND conversion_version >= 0)),
    CONSTRAINT ck_supplier_offer_factor CHECK(conversion_factor_snapshot > 0),
    CONSTRAINT ck_supplier_offer_quantity CHECK(minimum_order_quantity > 0 AND order_increment > 0),
    CONSTRAINT ck_supplier_offer_lead CHECK(lead_time_days IS NULL OR lead_time_days >= 0),
    CONSTRAINT ck_supplier_offer_status CHECK(lifecycle_status IN ('ACTIVE','INACTIVE')),
    CONSTRAINT ck_supplier_offer_version CHECK(version >= 0),
    INDEX ix_supplier_offer_supplier_status(supplier_id,lifecycle_status,product_id,id),
    INDEX ix_supplier_offer_product_status(product_id,lifecycle_status,supplier_id,id),
    INDEX ix_supplier_offer_unit(purchase_unit_code,product_id,lifecycle_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE supplier_quotations (
    id BINARY(16) NOT NULL PRIMARY KEY,
    offer_id BINARY(16) NOT NULL,
    quotation_version BIGINT NOT NULL,
    supplier_reference VARCHAR(120) NULL,
    price_per_purchase_unit DECIMAL(19,6) NOT NULL,
    currency CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'INR',
    price_basis VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    purchase_unit_snapshot VARCHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    conversion_id_snapshot BINARY(16) NULL,
    conversion_version_snapshot BIGINT NULL,
    conversion_factor_snapshot DECIMAL(19,6) NOT NULL,
    effective_from TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NULL,
    effective_to TIMESTAMP(6) NULL,
    quotation_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    commercial_notes VARCHAR(2000) NULL,
    change_reason VARCHAR(1000) NOT NULL,
    created_by BINARY(16) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uq_supplier_quote_version UNIQUE(offer_id,quotation_version),
    CONSTRAINT uq_supplier_quote_identity UNIQUE(offer_id,id),
    CONSTRAINT fk_supplier_quote_offer FOREIGN KEY(offer_id) REFERENCES supplier_offers(id) ON DELETE RESTRICT,
    CONSTRAINT fk_supplier_quote_actor FOREIGN KEY(created_by) REFERENCES employees(id) ON DELETE RESTRICT,
    CONSTRAINT ck_supplier_quote_version CHECK(quotation_version > 0),
    CONSTRAINT ck_supplier_quote_price CHECK(price_per_purchase_unit > 0),
    CONSTRAINT ck_supplier_quote_currency CHECK(currency='INR'),
    CONSTRAINT ck_supplier_quote_basis CHECK(price_basis IN ('TAX_INCLUSIVE','TAX_EXCLUSIVE')),
    CONSTRAINT ck_supplier_quote_factor CHECK(conversion_factor_snapshot > 0),
    CONSTRAINT ck_supplier_quote_conversion CHECK((conversion_id_snapshot IS NULL AND conversion_version_snapshot IS NULL) OR (conversion_id_snapshot IS NOT NULL AND conversion_version_snapshot >= 0)),
    CONSTRAINT ck_supplier_quote_expiry CHECK(expires_at IS NULL OR expires_at > effective_from),
    CONSTRAINT ck_supplier_quote_effective CHECK(effective_to IS NULL OR effective_to >= effective_from),
    CONSTRAINT ck_supplier_quote_status CHECK(quotation_status IN ('CURRENT','SUPERSEDED','WITHDRAWN')),
    CONSTRAINT ck_supplier_quote_reason CHECK(TRIM(change_reason)<>''),
    INDEX ix_supplier_quote_history(offer_id,quotation_version),
    INDEX ix_supplier_quote_expiry(quotation_status,expires_at,offer_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE supplier_offers
    ADD CONSTRAINT fk_supplier_offer_current_quote FOREIGN KEY(id,current_quotation_id)
        REFERENCES supplier_quotations(offer_id,id) ON DELETE RESTRICT;

CREATE TABLE product_preferred_offers (
    product_id BINARY(16) NOT NULL PRIMARY KEY,
    offer_id BINARY(16) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    selection_version BIGINT NOT NULL DEFAULT 0,
    selected_by BINARY(16) NOT NULL,
    selected_at TIMESTAMP(6) NOT NULL,
    reason VARCHAR(1000) NOT NULL,
    invalidated_at TIMESTAMP(6) NULL,
    invalidation_reason VARCHAR(1000) NULL,
    CONSTRAINT fk_product_preferred_product FOREIGN KEY(product_id) REFERENCES products(id) ON DELETE RESTRICT,
    CONSTRAINT fk_product_preferred_offer FOREIGN KEY(offer_id,product_id) REFERENCES supplier_offers(id,product_id) ON DELETE RESTRICT,
    CONSTRAINT fk_product_preferred_actor FOREIGN KEY(selected_by) REFERENCES employees(id) ON DELETE RESTRICT,
    CONSTRAINT ck_product_preferred_version CHECK(selection_version >= 0),
    CONSTRAINT ck_product_preferred_reason CHECK(TRIM(reason)<>''),
    CONSTRAINT ck_product_preferred_invalidation CHECK((active=TRUE AND invalidated_at IS NULL) OR (active=FALSE AND invalidated_at IS NOT NULL)),
    INDEX ix_product_preferred_offer(offer_id,active,product_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE product_preferred_offer_history (
    id BINARY(16) NOT NULL PRIMARY KEY,
    product_id BINARY(16) NOT NULL,
    previous_offer_id BINARY(16) NULL,
    new_offer_id BINARY(16) NULL,
    actor_employee_id BINARY(16) NOT NULL,
    action VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason VARCHAR(1000) NOT NULL,
    occurred_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_preferred_history_product FOREIGN KEY(product_id) REFERENCES products(id) ON DELETE RESTRICT,
    CONSTRAINT fk_preferred_history_previous FOREIGN KEY(previous_offer_id) REFERENCES supplier_offers(id) ON DELETE RESTRICT,
    CONSTRAINT fk_preferred_history_new FOREIGN KEY(new_offer_id) REFERENCES supplier_offers(id) ON DELETE RESTRICT,
    CONSTRAINT fk_preferred_history_actor FOREIGN KEY(actor_employee_id) REFERENCES employees(id) ON DELETE RESTRICT,
    CONSTRAINT ck_preferred_history_action CHECK(action IN ('SELECTED','REPLACED','REMOVED','INVALIDATED')),
    CONSTRAINT ck_preferred_history_reason CHECK(TRIM(reason)<>''),
    INDEX ix_preferred_history_product_time(product_id,occurred_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
