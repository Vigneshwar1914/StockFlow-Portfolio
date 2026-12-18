package com.stockflow.employee;

import com.stockflow.auth.AuthenticationSessionService;
import com.stockflow.auth.RecruiterAccessPolicy;
import com.stockflow.auth.RefreshTokenSecrets;
import com.stockflow.auth.SessionRevocationReason;
import com.stockflow.platform.audit.SecurityAuditService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static com.stockflow.employee.EmployeeAccessStore.bytes;
import static com.stockflow.employee.EmployeeLifecycleStatus.*;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
class AccountActions {
    enum Purpose {
        ACTIVATION(Duration.ofHours(24)), RESET(Duration.ofMinutes(15));
        final Duration validity;
        Purpose(Duration validity) { this.validity = validity; }
    }
    private final JdbcClient jdbc;
    private final EmployeeRepository employees;
    private final EmployeeCredentialWriter credentials;
    private final EmployeeAccessStore access;
    private final PasswordHashingService passwords;
    private final AuthenticationSessionService sessions;
    private final RefreshTokenSecrets secrets;
    private final AccountMail mail;
    private final Clock clock;
    private final SecurityAuditService audit;
    private final RecruiterAccessPolicy recruiterAccess;

    AccountActions(JdbcClient jdbc, EmployeeRepository employees, EmployeeCredentialWriter credentials,
                   PasswordHashingService passwords, AuthenticationSessionService sessions, RefreshTokenSecrets secrets,
                   AccountMail mail, Clock clock, EmployeeAccessStore access, SecurityAuditService audit,
                   RecruiterAccessPolicy recruiterAccess) {
        this.jdbc = jdbc;
        this.employees = employees;
        this.credentials = credentials;
        this.access = access;
        this.passwords = passwords;
        this.sessions = sessions;
        this.secrets = secrets;
        this.mail = mail;
        this.clock = clock;
        this.audit = audit;
        this.recruiterAccess = recruiterAccess;
    }

    void issue(String email, Purpose purpose) {
        if (email == null || email.isBlank() || email.length() > 254) return;
        var owner = jdbc.sql("SELECT id FROM employees WHERE email=?").param(EmployeeCanonicalizer.email(email))
                .query(byte[].class).optional();
        if (owner.isEmpty()) return;
        if (recruiterAccess.isConfiguredRecruiter(EmployeeAccessStore.uuid(owner.get()))) return;
        Employee employee = lock(owner.get());
        if (!employee.getEmail().equals(EmployeeCanonicalizer.email(email)) || !eligible(employee, purpose)) return;
        var previous = jdbc.sql("""
                SELECT issued_at, window_start, issue_count FROM account_action_tokens
                WHERE employee_id=? AND purpose=? FOR UPDATE
                """).params(owner.get(), purpose.name()).query((rs,n) -> new Window(rs.getTimestamp(1).toInstant(),
                        rs.getTimestamp(2).toInstant(), rs.getInt(3))).optional().orElse(null);
        Instant now = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        if (previous != null && now.isBefore(previous.last.plusSeconds(60))) return;
        boolean sameWindow = previous != null && now.isBefore(previous.start.plusSeconds(3600));
        int count = sameWindow ? previous.count + 1 : 1;
        if (count > 5) return;
        String token = secrets.generate();
        String statement = previous == null ? """
                INSERT INTO account_action_tokens(token_hash,authorization_version,issued_at,expires_at,
                    window_start,issue_count,employee_id,purpose) VALUES (?,?,?,?,?,?,?,?)
                """ : """
                UPDATE account_action_tokens SET token_hash=?,authorization_version=?,issued_at=?,expires_at=?,
                    window_start=?,issue_count=? WHERE employee_id=? AND purpose=?
                """;
        jdbc.sql(statement).params(secrets.hash(token), employee.getAuthorizationVersion(), Timestamp.from(now),
                Timestamp.from(now.plus(purpose.validity)), Timestamp.from(sameWindow ? previous.start : now),
                count, owner.get(), purpose.name()).update();
        audit.record(purpose == Purpose.ACTIVATION ? SecurityAuditService.Event.ACTIVATION_ISSUED
                        : SecurityAuditService.Event.PASSWORD_RESET_ISSUED,
                SecurityAuditService.Outcome.SUCCEEDED, null, employee.getId(), null);
        String recipient = employee.getEmail();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { mail.send(recipient, purpose == Purpose.ACTIVATION, token); }
        });
    }

    void consume(byte[] hash, Purpose purpose, String encoded) {
        var owner = jdbc.sql("SELECT employee_id FROM account_action_tokens WHERE token_hash=? AND purpose=?")
                .params(hash, purpose.name()).query(byte[].class).optional().orElseThrow(AccountActions::invalid);
        if (recruiterAccess.isConfiguredRecruiter(EmployeeAccessStore.uuid(owner))) throw invalid();
        Employee employee = lock(owner);
        if (!eligible(employee, purpose)) throw invalid();
        int consumed = jdbc.sql("""
                UPDATE account_action_tokens SET token_hash=NULL WHERE employee_id=? AND purpose=?
                AND token_hash=? AND authorization_version=? AND expires_at>?
                """).params(owner, purpose.name(), hash, employee.getAuthorizationVersion(), Timestamp.from(clock.instant())).update();
        if (consumed != 1) throw invalid();
        if (purpose == Purpose.ACTIVATION) {
            employee.changeLifecycle(ACTIVE);
            credentials.storeInitialCredential(employee.getId(), encoded);
            audit.record(SecurityAuditService.Event.PASSWORD_ACTIVATED, SecurityAuditService.Outcome.SUCCEEDED,
                    null, employee.getId(), null);
        } else {
            replacePassword(employee, encoded, SessionRevocationReason.PASSWORD_RESET);
        }
    }

    void change(Jwt jwt, String current, String encoded) {
        if (jwt == null) throw invalid();
        UUID employeeId;
        UUID sessionId;
        Long version;
        try {
            employeeId = UUID.fromString(jwt.getSubject());
            sessionId = UUID.fromString(jwt.getClaimAsString("sid"));
            version = jwt.getClaim("authorization_version");
        } catch (RuntimeException malformed) { throw invalid(); }
        if (recruiterAccess.isConfiguredRecruiter(employeeId)) throw invalid();
        Employee employee = lock(bytes(employeeId));
        if (version == null || !sessions.isCurrentForUpdate(sessionId, employeeId, version)
                || !passwords.matches(current, credentials.usableHash(employeeId))) throw invalid();
        replacePassword(employee, encoded, SessionRevocationReason.PASSWORD_CHANGED);
    }

    void replacePassword(Employee employee, String encoded, SessionRevocationReason reason) {
        int rows = jdbc.sql("UPDATE employee_credentials SET password_hash=? WHERE employee_id=?")
                .params(encoded, bytes(employee.getId())).update();
        if (rows != 1) throw invalid();
        employee.advanceAuthorizationVersion();
        employees.flush();
        sessions.revokeAllForEmployee(employee.getId(), reason);
        audit.record(reason == SessionRevocationReason.PASSWORD_CHANGED ? SecurityAuditService.Event.PASSWORD_CHANGED
                        : SecurityAuditService.Event.PASSWORD_RESET,
                SecurityAuditService.Outcome.SUCCEEDED, employee.getId(), employee.getId(), null);
    }

    private Employee lock(byte[] owner) {
        return employees.findForCredentialWrite(EmployeeAccessStore.uuid(owner)).orElseThrow(AccountActions::invalid);
    }

    private boolean eligible(Employee employee, Purpose purpose) {
        if (employee.isAccountLocked()) return false;
        if (purpose == Purpose.RESET) return employee.getLifecycleStatus() == ACTIVE && access.hasCredentials(employee.getId());
        return employee.getLifecycleStatus() == PENDING_ACTIVATION && !access.hasCredentials(employee.getId());
    }
    static IllegalArgumentException invalid() { return new IllegalArgumentException("Account request is invalid or expired."); }
    private record Window(Instant last, Instant start, int count) {}
}
