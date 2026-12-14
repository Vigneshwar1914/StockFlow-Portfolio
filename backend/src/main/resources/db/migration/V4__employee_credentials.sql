CREATE TABLE employee_credentials (
    employee_id BINARY(16) NOT NULL,
    password_hash VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (employee_id),
    CONSTRAINT fk_employee_credentials_employee FOREIGN KEY (employee_id)
        REFERENCES employees (id),
    CONSTRAINT ck_employee_credentials_argon2id CHECK (
        password_hash LIKE '$argon2id$v=19$m=19456,t=2,p=1$%'
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
