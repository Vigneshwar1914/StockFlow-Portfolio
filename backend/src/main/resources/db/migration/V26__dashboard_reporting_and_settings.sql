CREATE TABLE organization_settings (
    singleton_id TINYINT NOT NULL PRIMARY KEY,
    organization_name VARCHAR(160) NOT NULL,
    time_zone VARCHAR(64) NOT NULL DEFAULT 'UTC',
    updated_by BINARY(16) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_organization_settings_singleton CHECK(singleton_id=1),
    CONSTRAINT ck_organization_settings_name CHECK(TRIM(organization_name)<>''),
    CONSTRAINT ck_organization_settings_version CHECK(version>=0),
    CONSTRAINT fk_organization_settings_actor FOREIGN KEY(updated_by) REFERENCES employees(id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE employee_profile_preferences (
    employee_id BINARY(16) NOT NULL PRIMARY KEY,
    color_scheme VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'SYSTEM',
    locale_code VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'en-IN',
    updated_at TIMESTAMP(6) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_profile_preferences_employee FOREIGN KEY(employee_id) REFERENCES employees(id) ON DELETE CASCADE,
    CONSTRAINT ck_profile_preferences_scheme CHECK(color_scheme IN ('SYSTEM','LIGHT','DARK')),
    CONSTRAINT ck_profile_preferences_version CHECK(version>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
