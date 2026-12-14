ALTER TABLE employees
    ADD COLUMN authorization_version BIGINT NOT NULL DEFAULT 0;

CREATE TABLE employee_login_throttles (
    employee_id BINARY(16) NOT NULL,
    failed_attempts TINYINT UNSIGNED NOT NULL DEFAULT 0,
    locked_until TIMESTAMP(6) NULL,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (employee_id),
    CONSTRAINT fk_login_throttle_employee FOREIGN KEY (employee_id) REFERENCES employees (id),
    CONSTRAINT ck_login_throttle_failures CHECK (failed_attempts <= 10),
    INDEX ix_login_throttle_locked_until (locked_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE authentication_sessions (
    id BINARY(16) NOT NULL,
    employee_id BINARY(16) NOT NULL,
    authorization_version BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    last_activity_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    absolute_expires_at TIMESTAMP(6) NOT NULL,
    revoked_at TIMESTAMP(6) NULL,
    revoke_reason VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    version BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT fk_auth_session_employee FOREIGN KEY (employee_id) REFERENCES employees (id),
    CONSTRAINT ck_auth_session_expiry CHECK (absolute_expires_at > created_at),
    CONSTRAINT ck_auth_session_revocation CHECK ((revoked_at IS NULL AND revoke_reason IS NULL) OR (revoked_at IS NOT NULL AND revoke_reason IS NOT NULL)),
    INDEX ix_auth_sessions_employee_active (employee_id, revoked_at, absolute_expires_at),
    INDEX ix_auth_sessions_absolute_expiry (absolute_expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE refresh_tokens (
    id BINARY(16) NOT NULL,
    session_id BINARY(16) NOT NULL,
    token_hash BINARY(32) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    expires_at TIMESTAMP(6) NOT NULL,
    consumed_at TIMESTAMP(6) NULL,
    replaced_by BINARY(16) NULL,
    PRIMARY KEY (id),
    CONSTRAINT uq_refresh_tokens_hash UNIQUE (token_hash),
    CONSTRAINT fk_refresh_token_session FOREIGN KEY (session_id) REFERENCES authentication_sessions (id),
    CONSTRAINT fk_refresh_token_replacement FOREIGN KEY (replaced_by) REFERENCES refresh_tokens (id),
    CONSTRAINT ck_refresh_token_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_refresh_token_replacement CHECK ((consumed_at IS NULL AND replaced_by IS NULL) OR (consumed_at IS NOT NULL)),
    INDEX ix_refresh_tokens_session (session_id, expires_at, consumed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE login_ip_windows (
    ip_hash BINARY(32) NOT NULL,
    window_started_at TIMESTAMP(6) NOT NULL,
    request_count TINYINT UNSIGNED NOT NULL,
    PRIMARY KEY (ip_hash),
    CONSTRAINT ck_login_ip_window_count CHECK (request_count <= 31),
    INDEX ix_login_ip_window_expiry (window_started_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
