package com.stockflow.auth;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Serializes account throttle state through the employee row; active lockouts are immutable until expiry. */
@Service
public class LoginThrottleService {
    private final JdbcTemplate jdbc;
    private final AccountLockoutPolicy policy;
    private final Clock clock;

    public LoginThrottleService(JdbcTemplate jdbc, AccountLockoutPolicy policy, Clock clock) {
        this.jdbc = jdbc;
        this.policy = policy;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Optional<Duration> remainingRestriction(UUID employeeId) {
        Instant now = clock.instant();
        return jdbc.query("SELECT locked_until FROM employee_login_throttles WHERE employee_id = ?",
                result -> {
                    if (!result.next()) return Optional.empty();
                    Instant lockedUntil = result.getTimestamp(1) == null ? null : result.getTimestamp(1).toInstant();
                    return lockedUntil != null && lockedUntil.isAfter(now)
                            ? Optional.of(Duration.between(now, lockedUntil)) : Optional.empty();
                }, LoginThrottleService.bytes(employeeId));
    }

    @Transactional
    public FailureResult recordFailure(UUID employeeId) {
        byte[] id = bytes(employeeId);
        boolean eligible = jdbc.query("SELECT lifecycle_status, account_locked FROM employees WHERE id = ? FOR UPDATE",
                result -> result.next() && "ACTIVE".equals(result.getString(1)) && !result.getBoolean(2), id);
        if (!eligible) return new FailureResult(false, Optional.empty());
        Instant now = clock.instant();
        ThrottleState state = jdbc.query("SELECT failed_attempts, locked_until FROM employee_login_throttles WHERE employee_id = ?",
                result -> {
                    if (!result.next()) return new ThrottleState(0, null);
                    var timestamp = result.getTimestamp(2);
                    return new ThrottleState(result.getInt(1), timestamp == null ? null : timestamp.toInstant());
                }, id);
        if (state.lockedUntil() != null && state.lockedUntil().isAfter(now)) {
            return new FailureResult(true, Optional.of(Duration.between(now, state.lockedUntil())));
        }
        int failures = Math.min(10, state.failures() + 1);
        Optional<Duration> restriction = policy.restrictionForFailure(failures);
        Instant lockedUntil = restriction.map(now::plus).orElse(null);
        jdbc.update("INSERT INTO employee_login_throttles (employee_id, failed_attempts, locked_until, updated_at) "
                        + "VALUES (?, ?, ?, ?) AS incoming ON DUPLICATE KEY UPDATE "
                        + "failed_attempts = incoming.failed_attempts, locked_until = incoming.locked_until, "
                        + "updated_at = incoming.updated_at", id, failures,
                lockedUntil == null ? null : java.sql.Timestamp.from(lockedUntil), java.sql.Timestamp.from(now));
        return new FailureResult(false, restriction);
    }

    @Transactional
    public boolean clearAfterSuccessfulLogin(UUID employeeId) {
        byte[] id = bytes(employeeId);
        boolean eligible = jdbc.query("SELECT lifecycle_status, account_locked FROM employees WHERE id = ? FOR UPDATE",
                result -> result.next() && "ACTIVE".equals(result.getString(1)) && !result.getBoolean(2), id);
        if (!eligible) return false;
        Instant now = clock.instant();
        Instant current = jdbc.query("SELECT locked_until FROM employee_login_throttles WHERE employee_id = ?",
                result -> {
                    if (!result.next()) return null;
                    var timestamp = result.getTimestamp(1);
                    return timestamp == null ? null : timestamp.toInstant();
                }, id);
        if (current != null && current.isAfter(now)) return false;
        jdbc.update("DELETE FROM employee_login_throttles WHERE employee_id = ?", id);
        return true;
    }

    static byte[] bytes(UUID value) {
        return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
    }

    public record FailureResult(boolean alreadyRestricted, Optional<Duration> newRestriction) { }
    private record ThrottleState(int failures, Instant lockedUntil) { }
}
