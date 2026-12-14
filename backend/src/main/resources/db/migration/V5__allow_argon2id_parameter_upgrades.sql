ALTER TABLE employee_credentials
    DROP CHECK ck_employee_credentials_argon2id,
    ADD CONSTRAINT ck_employee_credentials_argon2id CHECK (
        password_hash LIKE '$argon2id$v=19$%'
    );
