ALTER TABLE authentication_sessions
    ADD COLUMN last_reauthenticated_at TIMESTAMP(6) NULL AFTER created_at,
    ADD CONSTRAINT ck_session_reauthentication CHECK (
        last_reauthenticated_at IS NULL OR
        last_reauthenticated_at >= created_at
    );
