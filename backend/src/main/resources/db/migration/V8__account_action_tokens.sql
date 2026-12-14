CREATE TABLE account_action_tokens (
    employee_id BINARY(16) NOT NULL,
    purpose ENUM('ACTIVATION','RESET') NOT NULL,
    token_hash BINARY(32) NULL,
    authorization_version BIGINT NOT NULL,
    issued_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    window_start TIMESTAMP(6) NOT NULL,
    issue_count TINYINT UNSIGNED NOT NULL,
    PRIMARY KEY (employee_id, purpose),
    UNIQUE KEY uq_account_action_hash (token_hash),
    FOREIGN KEY (employee_id) REFERENCES employees(id),
    CHECK (issue_count BETWEEN 1 AND 5),
    CHECK (expires_at > issued_at AND issued_at >= window_start)
) ENGINE=InnoDB;
