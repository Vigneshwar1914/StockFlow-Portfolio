package com.stockflow.platform.audit;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.ByteBuffer;
import java.time.Clock;
import java.sql.Timestamp;
import java.util.UUID;

/** Minimal append-only audit writer for security and account lifecycle events. */
@Service
public class SecurityAuditService {
    public enum Event {
        LOGIN_SUCCESS, LOGIN_FAILURE, REFRESH_SUCCESS, REFRESH_FAILURE, REAUTH_SUCCESS, REAUTH_FAILURE,
        SESSION_REVOKED, ACTIVATION_ISSUED, PASSWORD_RESET_ISSUED, PASSWORD_ACTIVATED, PASSWORD_RESET, PASSWORD_CHANGED,
        ADMIN_BOOTSTRAP, ADMIN_RECOVERY, EMPLOYEE_CREATED, EMPLOYEE_PROFILE_CHANGED,
        EMPLOYEE_DEACTIVATED, EMPLOYEE_REACTIVATED, EMPLOYEE_LOCKED, EMPLOYEE_UNLOCKED,
        ROLE_ASSIGNED, ROLE_REVOKED, WAREHOUSE_ASSIGNED, WAREHOUSE_REVOKED,
        EMAIL_CHANGE_REQUESTED, EMAIL_CHANGED
    }
    public enum Outcome { SUCCEEDED, FAILED }

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public SecurityAuditService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Joins the caller's transaction so successful events cannot outlive a rolled-back change. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(Event event, Outcome outcome, UUID actor, UUID subject, UUID session) {
        jdbc.update("INSERT INTO security_audit_events(id,occurred_at,event_type,outcome,actor_employee_id,subject_employee_id,session_id) VALUES(?,?,?,?,?,?,?)",
                bytes(UUID.randomUUID()), Timestamp.from(clock.instant()), event.name(), outcome.name(),
                bytes(actor), bytes(subject), bytes(session));
    }

    /** Durable failure record, independent of the failed request's transaction. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(Event event, UUID actor, UUID subject, UUID session) {
        recordRow(event, Outcome.FAILED, actor, subject, session);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordStandalone(Event event, Outcome outcome, UUID actor, UUID subject, UUID session) {
        recordRow(event, outcome, actor, subject, session);
    }

    private void recordRow(Event event, Outcome outcome, UUID actor, UUID subject, UUID session) {
        jdbc.update("INSERT INTO security_audit_events(id,occurred_at,event_type,outcome,actor_employee_id,subject_employee_id,session_id) VALUES(?,?,?,?,?,?,?)",
                bytes(UUID.randomUUID()), Timestamp.from(clock.instant()), event.name(), outcome.name(),
                bytes(actor), bytes(subject), bytes(session));
    }

    private static byte[] bytes(UUID value) {
        return value == null ? null : ByteBuffer.allocate(16).putLong(value.getMostSignificantBits())
                .putLong(value.getLeastSignificantBits()).array();
    }
}
