package com.stockflow.auth;

import com.stockflow.auth.AuthenticationSessionService.SessionActor;
import com.stockflow.auth.AuthenticationSessionService.SessionSummary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import com.stockflow.platform.audit.SecurityAuditService;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
class AuthenticationSessionStore {
    static final Duration ABSOLUTE_LIFETIME = Duration.ofHours(8);
    static final Duration IDLE_TIMEOUT = Duration.ofMinutes(30);
    static final int MAX_SESSIONS = 3;
    private static final int CLEANUP_SESSION_LIMIT = 25;
    private static final int CLEANUP_TOKEN_LIMIT = 100;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final SecurityAuditService audit;
    private final RecruiterAccessPolicy recruiterAccess;

    @org.springframework.beans.factory.annotation.Autowired
    AuthenticationSessionStore(JdbcTemplate jdbc, Clock clock, SecurityAuditService audit,
                               RecruiterAccessPolicy recruiterAccess) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.audit = audit;
        this.recruiterAccess = recruiterAccess;
    }

    AuthenticationSessionStore(JdbcTemplate jdbc, Clock clock, SecurityAuditService audit) {
        this(jdbc, clock, audit, RecruiterAccessPolicy.disabled(jdbc));
    }

    AuthenticationSessionStore(JdbcTemplate jdbc, Clock clock) {
        this(jdbc, clock, new SecurityAuditService(jdbc, clock));
    }

    // The employee row serializes this employee's sessions. Avoid index gap locks across employees.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    void create(UUID sessionId, UUID employeeId, long authVersion, UUID tokenId, byte[] tokenHash) {
        byte[] employeeBytes = LoginThrottleService.bytes(employeeId);
        Long currentVersion = lockEligibleEmployee(employeeBytes);
        if (currentVersion == null || currentVersion != authVersion) throw new InvalidAuthenticationException();

        Instant now = clock.instant();
        RecruiterAccessPolicy.SessionLimits limits = recruiterAccess.sessionLimits(employeeId);
        Timestamp idleCutoff = Timestamp.from(now.minus(limits.idleTimeout()));
        List<byte[]> activeSessions = jdbc.queryForList("SELECT id FROM authentication_sessions "
                        + "WHERE employee_id = ? AND revoked_at IS NULL AND absolute_expires_at > ? "
                        + "AND last_activity_at > ? LIMIT ? FOR UPDATE", byte[].class,
                employeeBytes, Timestamp.from(now), idleCutoff, limits.maximumSessions());
        if (activeSessions.size() >= limits.maximumSessions()) throw new SessionLimitExceededException(limits.maximumSessions());

        Instant expires = now.plus(limits.absoluteLifetime());
        jdbc.update("INSERT INTO authentication_sessions (id, employee_id, authorization_version, created_at, "
                        + "last_activity_at, absolute_expires_at, version) VALUES (?, ?, ?, ?, ?, ?, 0)",
                LoginThrottleService.bytes(sessionId), employeeBytes, authVersion, Timestamp.from(now), Timestamp.from(now),
                Timestamp.from(expires));
        jdbc.update("INSERT INTO refresh_tokens (id, session_id, token_hash, created_at, expires_at) VALUES (?, ?, ?, ?, ?)",
                LoginThrottleService.bytes(tokenId), LoginThrottleService.bytes(sessionId), tokenHash, Timestamp.from(now),
                Timestamp.from(expires));
        audit.record(SecurityAuditService.Event.LOGIN_SUCCESS, SecurityAuditService.Outcome.SUCCEEDED,
                employeeId, employeeId, sessionId);
    }

    @Transactional(readOnly = true)
    boolean isCurrent(UUID sessionId, UUID employeeId, long authVersion) {
        return isCurrent(sessionId, employeeId, authVersion, clock.instant());
    }

    private boolean isCurrent(UUID sessionId, UUID employeeId, long authVersion, Instant now) {
        return isCurrent(sessionId, employeeId, authVersion, now, "");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    boolean isCurrentForUpdate(UUID sessionId, UUID employeeId, long authVersion) {
        return isCurrent(sessionId, employeeId, authVersion, clock.instant(), " FOR UPDATE");
    }

    @Transactional
    boolean recordReauthentication(UUID sessionId, UUID employeeId, long authVersion) {
        byte[] employee = LoginThrottleService.bytes(employeeId);
        Long currentVersion = lockEligibleEmployee(employee);
        Instant now = clock.instant();
        if (currentVersion == null || currentVersion != authVersion) return false;
        Duration idleTimeout = recruiterAccess.sessionLimits(employeeId).idleTimeout();
        int updated = jdbc.update("UPDATE authentication_sessions SET last_reauthenticated_at=?, version=version+1 "
                        + "WHERE id=? AND employee_id=? AND authorization_version=? AND revoked_at IS NULL "
                        + "AND absolute_expires_at>? AND last_activity_at>?",
                Timestamp.from(now), LoginThrottleService.bytes(sessionId), employee, authVersion, Timestamp.from(now),
                Timestamp.from(now.minus(idleTimeout)));
        if (updated == 1) audit.record(SecurityAuditService.Event.REAUTH_SUCCESS, SecurityAuditService.Outcome.SUCCEEDED,
                employeeId, employeeId, sessionId);
        return updated == 1;
    }

    @Transactional(readOnly = true)
    boolean isRecentlyAuthenticated(UUID sessionId, UUID employeeId, long authVersion, Duration maximumAge) {
        Instant now = clock.instant();
        if (!recruiterAccess.accessPermitted(employeeId)) return false;
        Duration idleTimeout = recruiterAccess.sessionLimits(employeeId).idleTimeout();
        return jdbc.query("SELECT s.id FROM authentication_sessions s JOIN employees e ON e.id=s.employee_id "
                        + "WHERE s.id=? AND s.employee_id=? AND s.authorization_version=? AND e.authorization_version=? "
                        + "AND s.revoked_at IS NULL AND s.absolute_expires_at>? AND s.last_activity_at>? "
                        + "AND s.last_reauthenticated_at>? AND s.last_reauthenticated_at<=? "
                        + "AND e.lifecycle_status='ACTIVE' AND e.account_locked=FALSE",
                (org.springframework.jdbc.core.ResultSetExtractor<Boolean>) rs -> rs.next(),
                LoginThrottleService.bytes(sessionId), LoginThrottleService.bytes(employeeId), authVersion, authVersion,
                Timestamp.from(now), Timestamp.from(now.minus(idleTimeout)), Timestamp.from(now.minus(maximumAge)),
                Timestamp.from(now));
    }

    private boolean isCurrent(UUID sessionId, UUID employeeId, long authVersion, Instant now, String lockClause) {
        if (!recruiterAccess.accessPermitted(employeeId)) return false;
        Duration idleTimeout = recruiterAccess.sessionLimits(employeeId).idleTimeout();
        return jdbc.query("SELECT s.id FROM authentication_sessions s "
                        + "JOIN employees e ON e.id = s.employee_id WHERE s.id = ? AND s.employee_id = ? "
                        + "AND s.revoked_at IS NULL AND s.absolute_expires_at > ? AND s.last_activity_at > ? "
                        + "AND s.authorization_version = ? AND e.authorization_version = ? "
                        + "AND e.lifecycle_status = 'ACTIVE' AND e.account_locked = FALSE" + lockClause,
                (org.springframework.jdbc.core.ResultSetExtractor<Boolean>) rs -> rs.next(),
                LoginThrottleService.bytes(sessionId), LoginThrottleService.bytes(employeeId), Timestamp.from(now),
                Timestamp.from(now.minus(idleTimeout)), authVersion, authVersion);
    }

    @Transactional(readOnly = true)
    List<SessionSummary> listOwnSessions(SessionActor actor) {
        Instant now = clock.instant();
        Duration idleTimeout = recruiterAccess.sessionLimits(actor.employeeId()).idleTimeout();
        if (!isCurrent(actor.sessionId(), actor.employeeId(), actor.authorizationVersion(), now)) {
            throw new InvalidAuthenticationException();
        }
        return jdbc.query("SELECT id, created_at, last_activity_at, absolute_expires_at FROM authentication_sessions "
                        + "WHERE employee_id = ? AND authorization_version = ? AND revoked_at IS NULL "
                        + "AND absolute_expires_at > ? AND last_activity_at > ? ORDER BY created_at DESC, id",
                (rs, row) -> {
                    UUID id = uuid(rs.getBytes(1));
                    return new SessionSummary(id, rs.getTimestamp(2).toInstant(), rs.getTimestamp(3).toInstant(),
                            rs.getTimestamp(4).toInstant(), id.equals(actor.sessionId()));
                }, LoginThrottleService.bytes(actor.employeeId()), actor.authorizationVersion(), Timestamp.from(now),
                Timestamp.from(now.minus(idleTimeout)));
    }

    @Transactional
    boolean recordBusinessActivity(UUID sessionId, UUID employeeId, long authorizationVersion) {
        byte[] employee = LoginThrottleService.bytes(employeeId);
        Long currentVersion = lockEligibleEmployee(employee);
        if (currentVersion == null || currentVersion != authorizationVersion) return false;
        byte[] session = LoginThrottleService.bytes(sessionId);
        if (!lockOwnedSession(employee, session)) return false;
        Instant now = clock.instant();
        Duration idleTimeout = recruiterAccess.sessionLimits(employeeId).idleTimeout();
        return jdbc.update("UPDATE authentication_sessions SET last_activity_at = GREATEST(last_activity_at, ?) "
                        + "WHERE id = ? AND employee_id = ? AND revoked_at IS NULL AND authorization_version = ? "
                        + "AND absolute_expires_at > ? AND last_activity_at > ?", Timestamp.from(now), session, employee,
                authorizationVersion, Timestamp.from(now), Timestamp.from(now.minus(idleTimeout))) == 1;
    }

    @Transactional
    boolean recordRecruiterBusinessActivity(UUID sessionId, UUID employeeId, long authorizationVersion) {
        // Match refresh and revocation lock order. Concurrent page requests must not
        // upgrade shared locks acquired by a joined employee/session UPDATE.
        byte[] employee = LoginThrottleService.bytes(employeeId);
        Long currentVersion = lockEligibleEmployee(employee);
        if (currentVersion == null || currentVersion != authorizationVersion) return false;
        byte[] session = LoginThrottleService.bytes(sessionId);
        if (!lockOwnedSession(employee, session)) return false;
        Instant now = clock.instant();
        Duration idleTimeout = recruiterAccess.sessionLimits(employeeId).idleTimeout();
        return jdbc.update("UPDATE authentication_sessions SET last_activity_at = GREATEST(last_activity_at, ?) "
                        + "WHERE id = ? AND employee_id = ? AND authorization_version = ? "
                        + "AND revoked_at IS NULL AND absolute_expires_at > ? AND last_activity_at > ? "
                        + "AND last_activity_at <= ?",
                Timestamp.from(now), session, employee, authorizationVersion, Timestamp.from(now),
                Timestamp.from(now.minus(idleTimeout)), Timestamp.from(now.minus(Duration.ofMinutes(1)))) == 1;
    }

    @Transactional
    void revokeOwnSessions(SessionActor actor, UUID target) {
        byte[] employee = LoginThrottleService.bytes(actor.employeeId());
        Long currentVersion = lockEligibleEmployee(employee);
        if (currentVersion == null || currentVersion != actor.authorizationVersion()) return;
        byte[] currentSession = LoginThrottleService.bytes(actor.sessionId());
        Duration idleTimeout = recruiterAccess.sessionLimits(actor.employeeId()).idleTimeout();
        boolean found = jdbc.query("SELECT absolute_expires_at, last_activity_at FROM authentication_sessions "
                        + "WHERE id = ? AND employee_id = ? AND authorization_version = ? AND revoked_at IS NULL FOR UPDATE",
                rs -> {
                    if (!rs.next()) return false;
                    Instant now = clock.instant();
                    return rs.getTimestamp(1).toInstant().isAfter(now)
                            && rs.getTimestamp(2).toInstant().isAfter(now.minus(idleTimeout));
                }, currentSession, employee, actor.authorizationVersion());
        if (!found) return;
        Instant now = clock.instant();
        if (target == null) {
            int count = revokeEmployeeSessions(employee, now, SessionRevocationReason.USER_LOGOUT);
            if (count > 0) audit.record(SecurityAuditService.Event.SESSION_REVOKED,
                    SecurityAuditService.Outcome.SUCCEEDED, actor.employeeId(), actor.employeeId(), null);
        } else if (target.equals(actor.sessionId()) || ownsSession(employee, target)) {
            if (revoke(target, actor.employeeId(), now, SessionRevocationReason.USER_LOGOUT) > 0) {
                audit.record(SecurityAuditService.Event.SESSION_REVOKED, SecurityAuditService.Outcome.SUCCEEDED,
                        actor.employeeId(), actor.employeeId(), target);
            }
        }
    }

    @Transactional
    int revokeAllForEmployee(UUID employeeId, SessionRevocationReason reason) {
        boolean employeeExists = jdbc.query("SELECT id FROM employees WHERE id = ? FOR UPDATE",
                (org.springframework.jdbc.core.ResultSetExtractor<Boolean>) rs -> rs.next(),
                LoginThrottleService.bytes(employeeId));
        if (!employeeExists) return 0;
        int count = revokeEmployeeSessions(LoginThrottleService.bytes(employeeId), clock.instant(), reason);
        if (count > 0) audit.record(SecurityAuditService.Event.SESSION_REVOKED,
                SecurityAuditService.Outcome.SUCCEEDED, null, employeeId, null);
        return count;
    }

    private int revokeEmployeeSessions(byte[] employee, Instant now, SessionRevocationReason reason) {
        return jdbc.update("UPDATE authentication_sessions SET revoked_at = ?, revoke_reason = ?, version = version + 1 "
                        + "WHERE employee_id = ? AND revoked_at IS NULL", Timestamp.from(now), reason.name(),
                employee);
    }

    // Commit replay revocation before the service reports authentication failure, even for transactional callers.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    RefreshRotation rotate(byte[] presentedHash, UUID replacementId, byte[] replacementHash) {
        TokenReference reference = jdbc.query("SELECT t.session_id, s.employee_id FROM refresh_tokens t "
                        + "JOIN authentication_sessions s ON s.id = t.session_id WHERE t.token_hash = ?",
                rs -> rs.next() ? new TokenReference(uuid(rs.getBytes(1)), uuid(rs.getBytes(2))) : null,
                presentedHash);
        if (reference == null) {
            audit.record(SecurityAuditService.Event.REFRESH_FAILURE, SecurityAuditService.Outcome.FAILED,
                    null, null, null);
            return RefreshRotation.invalid();
        }

        Long employeeAuthorizationVersion = lockEligibleEmployee(LoginThrottleService.bytes(reference.employeeId()));
        if (employeeAuthorizationVersion == null) return failedRefresh(reference);

        SessionState session = jdbc.query("SELECT employee_id, authorization_version, absolute_expires_at, "
                        + "last_activity_at, revoked_at FROM authentication_sessions WHERE id = ? FOR UPDATE",
                rs -> rs.next() ? new SessionState(reference.sessionId(), uuid(rs.getBytes(1)), rs.getLong(2), rs.getTimestamp(3).toInstant(),
                        rs.getTimestamp(4).toInstant(), rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant()) : null,
                LoginThrottleService.bytes(reference.sessionId()));
        if (session == null) return failedRefresh(reference);

        TokenState token = jdbc.query("SELECT id, expires_at, consumed_at FROM refresh_tokens "
                        + "WHERE token_hash = ? AND session_id = ? FOR UPDATE",
                rs -> rs.next() ? new TokenState(uuid(rs.getBytes(1)), rs.getTimestamp(2).toInstant(),
                        rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toInstant()) : null,
                presentedHash, LoginThrottleService.bytes(reference.sessionId()));
        Instant now = clock.instant();
        Duration idleTimeout = recruiterAccess.sessionLimits(session.employeeId()).idleTimeout();
        if (token == null || session.revokedAt() != null) return failedRefresh(reference);
        if (token.consumedAt() != null) {
            if (revoke(session.sessionId(), session.employeeId(), now, SessionRevocationReason.REFRESH_REUSE) > 0) {
                audit.record(SecurityAuditService.Event.SESSION_REVOKED, SecurityAuditService.Outcome.SUCCEEDED,
                        null, session.employeeId(), session.sessionId());
            }
            audit.record(SecurityAuditService.Event.REFRESH_FAILURE, SecurityAuditService.Outcome.FAILED,
                    null, session.employeeId(), session.sessionId());
            return RefreshRotation.reused();
        }
        if (!token.expiresAt().isAfter(now) || !session.absoluteExpiresAt().isAfter(now)
                || !session.lastActivityAt().isAfter(now.minus(idleTimeout))) return failedRefresh(reference);

        if (session.authorizationVersion() != employeeAuthorizationVersion) return failedRefresh(reference);

        Instant replacementExpiry = session.absoluteExpiresAt();
        jdbc.update("INSERT INTO refresh_tokens (id, session_id, token_hash, created_at, expires_at) VALUES (?, ?, ?, ?, ?)",
                LoginThrottleService.bytes(replacementId), LoginThrottleService.bytes(session.sessionId()), replacementHash,
                Timestamp.from(now), Timestamp.from(replacementExpiry));
        int consumed = jdbc.update("UPDATE refresh_tokens SET consumed_at = ?, replaced_by = ? WHERE id = ? AND consumed_at IS NULL",
                Timestamp.from(now), LoginThrottleService.bytes(replacementId), LoginThrottleService.bytes(token.tokenId()));
        if (consumed != 1) throw new IllegalStateException("Refresh token rotation could not be completed.");
        audit.record(SecurityAuditService.Event.REFRESH_SUCCESS, SecurityAuditService.Outcome.SUCCEEDED,
                session.employeeId(), session.employeeId(), session.sessionId());
        return RefreshRotation.rotated(session.sessionId(), session.employeeId(), session.authorizationVersion());
    }

    private RefreshRotation failedRefresh(TokenReference reference) {
        audit.record(SecurityAuditService.Event.REFRESH_FAILURE, SecurityAuditService.Outcome.FAILED,
                null, reference.employeeId(), reference.sessionId());
        return RefreshRotation.invalid();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    int purgeExpiredBatch() {
        int removed = 0;
        int processedSessions = 0;
        byte[] recruiter = recruiterAccess.recruiterEmployeeId() == null
                ? null : LoginThrottleService.bytes(recruiterAccess.recruiterEmployeeId());
        while (processedSessions < CLEANUP_SESSION_LIMIT && removed < CLEANUP_TOKEN_LIMIT) {
            byte[] session = jdbc.query("SELECT s.id FROM authentication_sessions s "
                            + "WHERE s.absolute_expires_at <= ? AND (s.revoked_at IS NULL OR EXISTS "
                            + "(SELECT 1 FROM refresh_tokens t WHERE t.session_id = s.id) OR s.employee_id = ?) "
                            + "ORDER BY s.absolute_expires_at, s.id "
                            + "LIMIT 1 FOR UPDATE SKIP LOCKED",
                    rs -> rs.next() ? rs.getBytes(1) : null, Timestamp.from(clock.instant()), recruiter);
            if (session == null) break;
            processedSessions++;

            int tokensRemovedForSession = 0;
            while (removed < CLEANUP_TOKEN_LIMIT) {
                // Delete from the oldest end of the chain so V7's same-family foreign key remains valid.
                byte[] head = jdbc.query("SELECT t.id FROM refresh_tokens t WHERE t.session_id = ? AND NOT EXISTS "
                                + "(SELECT 1 FROM refresh_tokens predecessor WHERE predecessor.session_id = t.session_id "
                                + "AND predecessor.replaced_by = t.id) LIMIT 1",
                        rs -> rs.next() ? rs.getBytes(1) : null, session);
                if (head == null) break;
                int deleted = jdbc.update("DELETE FROM refresh_tokens WHERE id = ? AND session_id = ?", head, session);
                removed += deleted;
                tokensRemovedForSession += deleted;
            }
            int deletedSession = jdbc.update("DELETE FROM authentication_sessions WHERE id = ? "
                    + "AND (revoked_at IS NULL OR employee_id = ?) "
                    + "AND absolute_expires_at <= ? AND NOT EXISTS "
                    + "(SELECT 1 FROM refresh_tokens WHERE session_id = ?)", session, recruiter,
                    Timestamp.from(clock.instant()), session);
            if (tokensRemovedForSession == 0 && deletedSession == 0) break;
            if (removed >= CLEANUP_TOKEN_LIMIT && deletedSession == 0) break;
        }
        return removed;
    }

    private Long lockEligibleEmployee(byte[] employee) {
        Long version = jdbc.query("SELECT lifecycle_status, account_locked, authorization_version FROM employees WHERE id = ? FOR UPDATE",
                rs -> rs.next() && "ACTIVE".equals(rs.getString(1)) && !rs.getBoolean(2) ? rs.getLong(3) : null, employee);
        return version != null && recruiterAccess.accessPermitted(uuid(employee)) ? version : null;
    }

    private boolean lockOwnedSession(byte[] employee, byte[] session) {
        return jdbc.query("SELECT id FROM authentication_sessions WHERE id = ? AND employee_id = ? FOR UPDATE",
                (org.springframework.jdbc.core.ResultSetExtractor<Boolean>) rs -> rs.next(), session, employee);
    }

    private boolean ownsSession(byte[] employee, UUID session) {
        // Ownership is immutable. Reject foreign targets before an UPDATE can lock their rows.
        return jdbc.query("SELECT id FROM authentication_sessions WHERE id = ? AND employee_id = ?",
                (org.springframework.jdbc.core.ResultSetExtractor<Boolean>) rs -> rs.next(),
                LoginThrottleService.bytes(session), employee);
    }

    private int revoke(UUID sessionId, UUID employeeId, Instant at, SessionRevocationReason reason) {
        return jdbc.update("UPDATE authentication_sessions SET revoked_at = ?, revoke_reason = ?, version = version + 1 "
                        + "WHERE id = ? AND employee_id = ? AND revoked_at IS NULL", Timestamp.from(at), reason.name(),
                LoginThrottleService.bytes(sessionId), LoginThrottleService.bytes(employeeId));
    }

    private static UUID uuid(byte[] bytes) {
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(bytes);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    private record TokenReference(UUID sessionId, UUID employeeId) { }
    private record TokenState(UUID tokenId, Instant expiresAt, Instant consumedAt) { }
    private record SessionState(UUID sessionId, UUID employeeId, long authorizationVersion,
                                Instant absoluteExpiresAt, Instant lastActivityAt, Instant revokedAt) { }

    record RefreshRotation(Outcome outcome, UUID sessionId, UUID employeeId, long authorizationVersion) {
        static RefreshRotation invalid() { return new RefreshRotation(Outcome.INVALID, null, null, -1); }
        static RefreshRotation reused() { return new RefreshRotation(Outcome.REUSED, null, null, -1); }
        static RefreshRotation rotated(UUID sessionId, UUID employeeId, long version) {
            return new RefreshRotation(Outcome.ROTATED, sessionId, employeeId, version);
        }
        enum Outcome { INVALID, REUSED, ROTATED }
    }
}
