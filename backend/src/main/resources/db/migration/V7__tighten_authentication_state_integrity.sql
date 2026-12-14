ALTER TABLE employees
    ADD CONSTRAINT ck_employees_authorization_version CHECK (authorization_version >= 0);

ALTER TABLE authentication_sessions
    ADD CONSTRAINT ck_auth_session_authorization_version CHECK (authorization_version >= 0),
    ADD CONSTRAINT ck_auth_session_activity_after_creation CHECK (last_activity_at >= created_at);

ALTER TABLE refresh_tokens
    DROP CHECK ck_refresh_token_replacement,
    DROP FOREIGN KEY fk_refresh_token_replacement,
    ADD UNIQUE KEY uq_refresh_token_id_session (id, session_id),
    ADD CONSTRAINT fk_refresh_token_replacement_same_session FOREIGN KEY (replaced_by, session_id)
        REFERENCES refresh_tokens (id, session_id),
    ADD CONSTRAINT ck_refresh_token_replacement CHECK (
        (consumed_at IS NULL AND replaced_by IS NULL)
        OR (consumed_at IS NOT NULL AND replaced_by IS NOT NULL)
    ),
    ADD CONSTRAINT ck_refresh_token_consumed_after_creation CHECK (
        consumed_at IS NULL OR consumed_at >= created_at
    );

ALTER TABLE login_ip_windows
    DROP CHECK ck_login_ip_window_count,
    ADD CONSTRAINT ck_login_ip_window_count CHECK (request_count BETWEEN 1 AND 31);
