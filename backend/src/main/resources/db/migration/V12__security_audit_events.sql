CREATE TABLE security_audit_events (
    id BINARY(16) NOT NULL PRIMARY KEY,
    occurred_at TIMESTAMP(6) NOT NULL,
    event_type VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    outcome VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_employee_id BINARY(16) NULL,
    subject_employee_id BINARY(16) NULL,
    session_id BINARY(16) NULL,
    CONSTRAINT fk_security_audit_actor FOREIGN KEY (actor_employee_id) REFERENCES employees(id) ON DELETE SET NULL,
    CONSTRAINT fk_security_audit_subject FOREIGN KEY (subject_employee_id) REFERENCES employees(id) ON DELETE SET NULL,
    INDEX ix_security_audit_time (occurred_at, id),
    INDEX ix_security_audit_event_time (event_type, occurred_at),
    INDEX ix_security_audit_actor_time (actor_employee_id, occurred_at),
    INDEX ix_security_audit_subject_time (subject_employee_id, occurred_at),
    CHECK (outcome IN ('SUCCEEDED', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
