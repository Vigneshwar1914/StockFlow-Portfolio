package com.stockflow.auth;

import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class AuthenticationFoundationIT {
    @TestConfiguration
    static class FixedClockConfiguration {
        @Bean
        @Primary
        Clock fixedAuthClock() {
            return Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), java.time.ZoneOffset.UTC);
        }
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired AuthenticationSessionService sessions;
    @Autowired RefreshTokenRotationService rotations;
    @Autowired IpLoginRateLimiter ipLimiter;
    @Autowired IpLoginRateCounter ipCounter;
    @Autowired RefreshTokenSecrets refreshSecrets;
    @Autowired AuthenticationSessionStore sessionStore;
    @Autowired AccountLockoutPolicy lockoutPolicy;
    @Autowired LoginThrottleService loginThrottle;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired Clock clock;
    @Autowired ReauthenticationService reauthentication;
    @Autowired com.stockflow.employee.PasswordCredentialService passwordCredentials;

    @Test
    void explicitReauthenticationChecksPasswordAndDoesNotAuthenticateAnotherSession() {
        UUID employee=insertEmployee();
        passwordCredentials.initializeActiveEmployee(employee,"valid unique password phrase");
        var grant=sessions.create(employee,0);
        var request=new org.springframework.mock.web.MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        assertThatThrownBy(()->reauthentication.reauthenticate(principal(grant),"incorrect password",request))
                .isInstanceOf(InvalidAuthenticationException.class);
        assertThat(sessions.isRecentlyAuthenticated(grant.sessionId(),employee,0,Duration.ofMinutes(5))).isFalse();
        reauthentication.reauthenticate(principal(grant),"valid unique password phrase",request);
        assertThat(sessions.isRecentlyAuthenticated(grant.sessionId(),employee,0,Duration.ofMinutes(5))).isTrue();
        var other=sessions.create(employee,0);
        assertThat(sessions.isRecentlyAuthenticated(other.sessionId(),employee,0,Duration.ofMinutes(5))).isFalse();
        sessions.logoutCurrent(principal(grant));
        assertThat(sessions.isRecentlyAuthenticated(grant.sessionId(),employee,0,Duration.ofMinutes(5))).isFalse();
    }

    @Test
    void sessionRecentAuthenticationRequiresAnExplicitReauthenticationRecord() {
        UUID employee = insertEmployee();
        var grant = sessions.create(employee, 0L);
        UUID session = grant.sessionId();
        assertThat(sessions.isRecentlyAuthenticated(session, employee, 0L, Duration.ofMinutes(5))).isFalse();
        sessions.recordReauthentication(session, employee, 0L);
        assertThat(sessions.isRecentlyAuthenticated(session, employee, 0L, Duration.ofMinutes(5))).isTrue();
        assertThat(sessions.isRecentlyAuthenticated(UUID.randomUUID(), employee, 0L, Duration.ofMinutes(5))).isFalse();
        Instant exactBoundary = clock.instant().minus(Duration.ofMinutes(5));
        Instant oldCreation = clock.instant().minus(Duration.ofMinutes(6));
        jdbc.update("UPDATE authentication_sessions SET created_at=?, last_reauthenticated_at=? WHERE id=?",
                java.sql.Timestamp.from(oldCreation), java.sql.Timestamp.from(exactBoundary), bytes(session));
        assertThat(sessions.isRecentlyAuthenticated(session, employee, 0L, Duration.ofMinutes(5))).isFalse();
        Instant insideWindow = clock.instant().minus(Duration.ofMinutes(5)).plusSeconds(1);
        jdbc.update("UPDATE authentication_sessions SET last_reauthenticated_at=? WHERE id=?",
                java.sql.Timestamp.from(insideWindow), bytes(session));
        assertThat(sessions.isRecentlyAuthenticated(session, employee, 0L, Duration.ofMinutes(5))).isTrue();
        Instant sixMinutesAgo = clock.instant().minus(Duration.ofMinutes(6));
        Instant sevenMinutesAgo = clock.instant().minus(Duration.ofMinutes(7));
        jdbc.update("UPDATE authentication_sessions SET created_at=?, last_reauthenticated_at=? WHERE id=?",
                java.sql.Timestamp.from(sevenMinutesAgo), java.sql.Timestamp.from(sixMinutesAgo), bytes(session));
        assertThat(sessions.isRecentlyAuthenticated(session, employee, 0L, Duration.ofMinutes(5))).isFalse();
    }

    @Test
    void selfServiceListsOnlyOwnActiveSessionsAndRevokesOnlyOwnedTargets() throws Exception {
        UUID employee = insertEmployee();
        var current = sessions.create(employee, 0);
        var selected = sessions.create(employee, 0);
        var foreign = sessions.create(insertEmployee(), 0);
        var actor = principal(current);
        var listing = sessions.listOwnSessions(actor);
        assertThat(listing).extracting(AuthenticationSessionService.SessionSummary::sessionId)
                .containsExactlyInAnyOrder(current.sessionId(), selected.sessionId());
        assertThat(listing).filteredOn(AuthenticationSessionService.SessionSummary::currentSession)
                .extracting(AuthenticationSessionService.SessionSummary::sessionId).containsExactly(current.sessionId());
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        var json = mapper.readTree(mapper.writeValueAsString(listing.getFirst()));
        assertThat(json.propertyNames()).containsExactlyInAnyOrder("sessionId", "createdAt", "lastActivityAt",
                "absoluteExpiresAt", "currentSession");

        sessions.revokeOwnSession(actor, foreign.sessionId());
        assertThat(sessions.isCurrent(foreign.sessionId(), foreign.employeeId(), 0)).isTrue();
        sessions.revokeOwnSession(actor, selected.sessionId());
        var revokedAt = jdbc.queryForObject("SELECT revoked_at FROM authentication_sessions WHERE id = ?",
                java.sql.Timestamp.class, bytes(selected.sessionId()));
        sessions.revokeOwnSession(actor, selected.sessionId());
        assertThat(jdbc.queryForObject("SELECT revoked_at FROM authentication_sessions WHERE id = ?",
                java.sql.Timestamp.class, bytes(selected.sessionId()))).isEqualTo(revokedAt);
        assertThat(sessions.listOwnSessions(actor)).extracting(AuthenticationSessionService.SessionSummary::sessionId)
                .containsExactly(current.sessionId());
        assertThatThrownBy(() -> rotations.rotate(selected.refreshToken())).isInstanceOf(InvalidAuthenticationException.class);
    }

    @Test
    void selectingAForeignSessionDoesNotWaitForItsRowLock() {
        var actor = principal(sessions.create(insertEmployee(), 0));
        var foreign = sessions.create(insertEmployee(), 0);
        try (var executor = Executors.newSingleThreadExecutor()) {
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT id FROM authentication_sessions WHERE id = ? FOR UPDATE", byte[].class,
                        bytes(foreign.sessionId()));
                var attempt = executor.submit(() -> sessions.revokeOwnSession(actor, foreign.sessionId()));
                org.assertj.core.api.Assertions.assertThatCode(() -> attempt.get(5, TimeUnit.SECONDS))
                        .doesNotThrowAnyException();
            });
        }
        assertThat(sessions.isCurrent(foreign.sessionId(), foreign.employeeId(), 0)).isTrue();
    }

    @Test
    void logoutAllCannotBeRepeatedWithARevokedActorToRevokeANewSession() {
        UUID employee = insertEmployee();
        var current = sessions.create(employee, 0);
        var other = sessions.create(employee, 0);
        var actor = principal(current);
        sessions.logoutAll(actor);
        assertThat(sessions.isCurrent(current.sessionId(), employee, 0)).isFalse();
        assertThat(sessions.isCurrent(other.sessionId(), employee, 0)).isFalse();
        var later = sessions.create(employee, 0);
        sessions.logoutAll(actor);
        sessions.revokeOwnSession(actor, later.sessionId());
        assertThat(sessions.isCurrent(later.sessionId(), employee, 0)).isTrue();
        assertThatThrownBy(() -> sessions.listOwnSessions(actor)).isInstanceOf(InvalidAuthenticationException.class);
    }

    @Test
    void concurrentRefreshActivityAndLogoutAlwaysLeaveTheFamilyRevoked() throws Exception {
        var grant = sessions.create(insertEmployee(), 0);
        CyclicBarrier barrier = new CyclicBarrier(3);
        try (var executor = Executors.newFixedThreadPool(3)) {
            var refresh = executor.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                try {
                    return rotations.rotate(grant.refreshToken()).rawToken();
                } catch (InvalidAuthenticationException rejected) {
                    return null;
                }
            });
            var logout = executor.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                sessions.logoutCurrent(principal(grant));
                return null;
            });
            var activity = executor.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return sessions.recordBusinessActivity(principal(grant), true);
            });
            logout.get(30, TimeUnit.SECONDS);
            activity.get(30, TimeUnit.SECONDS);
            String replacement = refresh.get(30, TimeUnit.SECONDS);
            assertThat(sessions.isCurrent(grant.sessionId(), grant.employeeId(), 0)).isFalse();
            assertThat(sessions.recordBusinessActivity(principal(grant), true)).isFalse();
            assertThatThrownBy(() -> rotations.rotate(replacement == null ? grant.refreshToken() : replacement))
                    .isInstanceOf(InvalidAuthenticationException.class);
        }
    }

    @Test
    void unrelatedEmployeesCanCreateSessionsConcurrently() throws Exception {
        long namespace = UUID.randomUUID().getMostSignificantBits();
        CyclicBarrier barrier = new CyclicBarrier(8);
        try (var executor = Executors.newFixedThreadPool(8)) {
            var attempts = new ArrayList<java.util.concurrent.Future<AuthenticationSessionService.SessionGrant>>();
            var employees = new ArrayList<UUID>();
            for (int i = 0; i < 8; i++) {
                UUID employee = new UUID(namespace, i);
                String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
                jdbc.update("INSERT INTO employees (id, employee_code, email, first_name, lifecycle_status) "
                                + "VALUES (?, ?, ?, ?, 'ACTIVE')", bytes(employee), "SF-AUTH-" + suffix,
                        "auth-" + employee + "@stockflow.test", "Auth test");
                employees.add(employee);
            }
            for (UUID employee : employees) {
                attempts.add(executor.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return sessions.create(employee, 0);
                }));
            }
            for (var attempt : attempts) {
                var grant = attempt.get(30, TimeUnit.SECONDS);
                assertThat(sessions.isCurrent(grant.sessionId(), grant.employeeId(), 0)).isTrue();
            }
        }
    }

    @Test
    void sessionCreationAndLifecycleRevocationSerializeOnTheEmployee() throws Exception {
        UUID employee = insertEmployee();
        var original = sessions.create(employee, 0);
        var lifecycle = new TransactionTemplate(transactionManager);
        var ready = new java.util.concurrent.CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            java.util.concurrent.Future<Boolean> creation = lifecycle.execute(status -> {
                jdbc.update("UPDATE employees SET lifecycle_status = 'DEACTIVATED' WHERE id = ?", bytes(employee));
                assertThat(sessions.revokeAllForEmployee(employee, SessionRevocationReason.ACCOUNT_DEACTIVATED)).isEqualTo(1);
                var attempt = executor.submit(() -> {
                    ready.countDown();
                    try {
                        sessions.create(employee, 0);
                        return true;
                    } catch (InvalidAuthenticationException rejected) {
                        return false;
                    }
                });
                try {
                    assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
                return attempt;
            });
            assertThat(creation.get(30, TimeUnit.SECONDS)).isFalse();
        }
        jdbc.update("UPDATE employees SET lifecycle_status = 'ACTIVE' WHERE id = ?", bytes(employee));
        assertThat(sessions.isCurrent(original.sessionId(), employee, 0)).isFalse();
    }

    @Test
    void cleanupKeepsIdleAndRevokedRefreshFamiliesBeforeAbsoluteExpiry() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var clock = new MutableClock(Instant.parse("2000-01-01T00:00:00Z"));
            var store = new AuthenticationSessionStore(jdbc, clock);
            UUID idle = UUID.randomUUID();
            UUID revoked = UUID.randomUUID();
            UUID idleEmployee = insertEmployee();
            UUID revokedEmployee = insertEmployee();
            for (var entry : java.util.Map.of(idle, idleEmployee, revoked, revokedEmployee).entrySet()) {
                byte[] original = refreshSecrets.hash(refreshSecrets.generate());
                store.create(entry.getKey(), entry.getValue(), 0, UUID.randomUUID(), original);
                store.rotate(original, UUID.randomUUID(), refreshSecrets.hash(refreshSecrets.generate()));
            }
            store.revokeAllForEmployee(revokedEmployee, SessionRevocationReason.USER_LOGOUT);
            clock.advance(Duration.ofHours(8).minusSeconds(1));
            assertThat(store.isCurrent(idle, idleEmployee, 0)).isFalse();
            assertThat(store.recordBusinessActivity(idle, idleEmployee, 0)).isFalse();
            assertThat(store.purgeExpiredBatch()).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_tokens WHERE session_id IN (?, ?)",
                    Integer.class, bytes(idle), bytes(revoked))).isEqualTo(4);
            status.setRollbackOnly();
        });
    }

    @Test
    void cleanupPreservesLiveReplayHistoryAndRevocationMetadata() {
        var live = sessions.create(insertEmployee(), 0);
        rotations.rotate(live.refreshToken());
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var oldStore = new AuthenticationSessionStore(jdbc, Clock.fixed(Instant.parse("2001-01-01T00:00:00Z"),
                    java.time.ZoneOffset.UTC));
            UUID oldEmployee = insertEmployee();
            UUID expired = UUID.randomUUID();
            UUID revoked = UUID.randomUUID();
            String oldToken = refreshSecrets.generate();
            oldStore.create(expired, oldEmployee, 0, UUID.randomUUID(), refreshSecrets.hash(oldToken));
            for (int i = 0; i < 100; i++) {
                String successor = refreshSecrets.generate();
                oldStore.rotate(refreshSecrets.hash(oldToken), UUID.randomUUID(), refreshSecrets.hash(successor));
                oldToken = successor;
            }
            assertThat(sessionStore.purgeExpiredBatch()).isEqualTo(100);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_tokens WHERE session_id = ?", Integer.class,
                    bytes(expired))).isEqualTo(1);
            assertThat(sessionStore.purgeExpiredBatch()).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM authentication_sessions WHERE id = ?", Integer.class,
                    bytes(expired))).isZero();
            oldStore.create(revoked, oldEmployee, 0, UUID.randomUUID(), refreshSecrets.hash(refreshSecrets.generate()));
            oldStore.revokeAllForEmployee(oldEmployee, SessionRevocationReason.USER_LOGOUT);
            assertThat(sessionStore.purgeExpiredBatch()).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT revoke_reason FROM authentication_sessions WHERE id = ?", String.class,
                    bytes(revoked))).isEqualTo("USER_LOGOUT");
            status.setRollbackOnly();
        });
        assertThatThrownBy(() -> rotations.rotate(live.refreshToken())).isInstanceOf(InvalidAuthenticationException.class);
        assertThat(sessions.isCurrent(live.sessionId(), live.employeeId(), 0)).isFalse();
    }

    @Test
    void cleanupProcessesMultipleExpiredSessionsWithinItsBoundedBatch() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            UUID employee = insertEmployee();
            for (int index = 0; index < 26; index++) {
                UUID session = UUID.randomUUID();
                jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,created_at,"
                                + "last_activity_at,absolute_expires_at) VALUES(?,?,0,'1999-01-01 00:00:00',"
                                + "'1999-01-01 00:00:00','2000-01-01 00:00:00')",
                        bytes(session), bytes(employee));
                jdbc.update("INSERT INTO refresh_tokens(id,session_id,token_hash,created_at,expires_at) "
                                + "VALUES(?,?,?,'1999-01-01 00:00:00','2000-01-01 00:00:00')",
                        bytes(UUID.randomUUID()), bytes(session), refreshSecrets.hash(refreshSecrets.generate()));
            }

            assertThat(sessionStore.purgeExpiredBatch()).isEqualTo(25);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM authentication_sessions WHERE employee_id=?",
                    Integer.class, bytes(employee))).isEqualTo(1);
            assertThat(sessionStore.purgeExpiredBatch()).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM authentication_sessions WHERE employee_id=?",
                    Integer.class, bytes(employee))).isZero();
            status.setRollbackOnly();
        });
    }

    private static org.springframework.security.oauth2.jwt.Jwt principal(AuthenticationSessionService.SessionGrant grant) {
        return org.springframework.security.oauth2.jwt.Jwt.withTokenValue("test-principal").header("alg", "RS256")
                .subject(grant.employeeId().toString()).claim("sid", grant.sessionId().toString())
                .claim("authorization_version", grant.authorizationVersion()).build();
    }

    @Test
    void ipRateLimitCountsEveryRequestCapsCounterAndReturnsRetryAfter() {
        String peer = uniquePeer();
        byte[] digest = IpLoginRateLimiter.hashAddress(peer);
        for (int attempt = 0; attempt < 30; attempt++) ipLimiter.checkAndCount(peer);

        assertThatThrownBy(() -> ipLimiter.checkAndCount(peer))
                .isInstanceOf(IpLoginRateLimitException.class)
                .satisfies(exception -> assertThat(((IpLoginRateLimitException) exception).retryAfterSeconds())
                        .isBetween(1L, 60L));
        assertThat(jdbc.queryForObject("SELECT request_count FROM login_ip_windows WHERE ip_hash = ?", Integer.class, digest))
                .isEqualTo(31);
        assertThatThrownBy(() -> ipLimiter.checkAndCount(peer)).isInstanceOf(IpLoginRateLimitException.class);
        assertThat(jdbc.queryForObject("SELECT request_count FROM login_ip_windows WHERE ip_hash = ?", Integer.class, digest))
                .isEqualTo(31);
    }

    @Test
    void concurrentLoginRequestsShareOneSaturatedIpCounter() throws Exception {
        String peer = uniquePeer();
        CyclicBarrier barrier = new CyclicBarrier(8);
        try (var executor = Executors.newFixedThreadPool(8)) {
            var attempts = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < 8; i++) {
                attempts.add(executor.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    int allowed = 0;
                    for (int request = 0; request < 5; request++) {
                        try {
                            ipLimiter.checkAndCount(peer);
                            allowed++;
                        } catch (IpLoginRateLimitException limited) {
                            assertThat(limited.retryAfterSeconds()).isBetween(1L, 60L);
                        }
                    }
                    return allowed;
                }));
            }
            int allowed = 0;
            for (var attempt : attempts) allowed += attempt.get(30, TimeUnit.SECONDS);
            assertThat(allowed).isEqualTo(30);
            assertThat(jdbc.queryForObject("SELECT request_count FROM login_ip_windows WHERE ip_hash = ?",
                    Integer.class, IpLoginRateLimiter.hashAddress(peer))).isEqualTo(31);
        }
    }

    @Test
    void fixedWindowExpiresAtItsBoundaryUsingAControllableClock() {
        String peer = uniquePeer();
        byte[] digest = IpLoginRateLimiter.hashAddress(peer);
        MutableClock clock = new MutableClock(Instant.parse("2030-01-01T00:00:00Z"));
        IpLoginRateCounter counter = new IpLoginRateCounter(jdbc, clock);
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        for (int request = 0; request < 31; request++) {
            var decision = transaction.execute(status -> counter.count(digest));
            assertThat(decision.limited()).isEqualTo(request == 30);
        }
        assertThat(transaction.execute(status -> counter.count(digest)).limited()).isTrue();
        clock.advance(Duration.ofSeconds(60));
        assertThat(transaction.execute(status -> counter.count(digest)).limited()).isFalse();
        assertThat(jdbc.queryForObject("SELECT request_count FROM login_ip_windows WHERE ip_hash = ?", Integer.class, digest))
                .isEqualTo(1);
    }

    @Test
    void delayedPreviousWindowRequestCannotMoveWindowBackward() {
        byte[] digest = IpLoginRateLimiter.hashAddress(uniquePeer());
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        IpLoginRateCounter currentWindow = new IpLoginRateCounter(jdbc,
                new MutableClock(Instant.parse("2030-01-01T00:01:00Z")));
        IpLoginRateCounter delayedPreviousWindow = new IpLoginRateCounter(jdbc,
                new MutableClock(Instant.parse("2030-01-01T00:00:59Z")));

        transaction.execute(status -> currentWindow.count(digest));
        transaction.execute(status -> delayedPreviousWindow.count(digest));

        var row = jdbc.queryForMap("SELECT request_count, window_started_at FROM login_ip_windows WHERE ip_hash = ?", digest);
        assertThat(((Number) row.get("request_count")).intValue()).isEqualTo(2);
        assertThat(((java.sql.Timestamp) row.get("window_started_at")).toInstant())
                .isEqualTo(Instant.parse("2030-01-01T00:01:00Z"));
    }

    @Test
    void forwardedHeadersDoNotChangeTheSocketPeerRateLimitKey() {
        String peer = uniquePeer();
        String forwardedAddress = uniquePeer();
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setRemoteAddr(peer);
        request.addHeader("X-Forwarded-For", forwardedAddress);
        ipLimiter.checkAndCount(request);

        byte[] socketPeerHash = IpLoginRateLimiter.hashAddress(peer);
        byte[] forwardedHash = IpLoginRateLimiter.hashAddress(forwardedAddress);
        assertThat(jdbc.queryForObject("SELECT request_count FROM login_ip_windows WHERE ip_hash = ?", Integer.class,
                socketPeerHash)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM login_ip_windows WHERE ip_hash = ?", Integer.class,
                forwardedHash)).isZero();
    }

    @Test
    void accountLockoutProgressesAndActiveRequestsDoNotIncrementOrExtend() {
        UUID employeeId = insertEmployee();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-03T12:00:00Z"));
        LoginThrottleService throttles = new LoginThrottleService(jdbc, lockoutPolicy, clock);
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        List<Duration> durations = List.of(Duration.ofMinutes(1), Duration.ofMinutes(2), Duration.ofMinutes(4),
                Duration.ofMinutes(8), Duration.ofMinutes(12), Duration.ofMinutes(15));

        for (int failure = 1; failure <= 4; failure++) {
            java.util.Optional<Duration> noRestriction = transaction.execute(
                    status -> throttles.recordFailure(employeeId).newRestriction());
            assertThat(noRestriction).isEmpty();
        }
        for (int failure = 5; failure <= 10; failure++) {
            var result = transaction.execute(status -> throttles.recordFailure(employeeId));
            assertThat(result.newRestriction()).contains(durations.get(failure - 5));
            Instant originalLockUntil = jdbc.queryForObject("SELECT locked_until FROM employee_login_throttles WHERE employee_id = ?",
                    (rs, row) -> rs.getTimestamp(1).toInstant(), bytes(employeeId));
            var repeated = transaction.execute(status -> throttles.recordFailure(employeeId));
            assertThat(repeated.alreadyRestricted()).isTrue();
            assertThat(jdbc.queryForObject("SELECT failed_attempts FROM employee_login_throttles WHERE employee_id = ?",
                    Integer.class, bytes(employeeId))).isEqualTo(failure);
            Instant currentLockUntil = jdbc.queryForObject("SELECT locked_until FROM employee_login_throttles WHERE employee_id = ?",
                    (rs, row) -> rs.getTimestamp(1).toInstant(), bytes(employeeId));
            assertThat(currentLockUntil).isEqualTo(originalLockUntil);
            clock.advance(durations.get(failure - 5));
        }
        var eleventh = transaction.execute(status -> throttles.recordFailure(employeeId));
        assertThat(eleventh.newRestriction()).contains(Duration.ofMinutes(15));
        assertThat(jdbc.queryForObject("SELECT failed_attempts FROM employee_login_throttles WHERE employee_id = ?",
                Integer.class, bytes(employeeId))).isEqualTo(10);

        clock.advance(Duration.ofMinutes(15));
        boolean cleared = transaction.execute(status -> throttles.clearAfterSuccessfulLogin(employeeId));
        assertThat(cleared).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_login_throttles WHERE employee_id = ?",
                Integer.class, bytes(employeeId))).isZero();
    }

    @Test
    void concurrentFailuresStopCountingWhenTheFifthAttemptStartsLockout() throws Exception {
        UUID employeeId = insertEmployee();
        CyclicBarrier barrier = new CyclicBarrier(8);
        try (var executor = Executors.newFixedThreadPool(8)) {
            var attempts = new ArrayList<java.util.concurrent.Future<LoginThrottleService.FailureResult>>();
            for (int i = 0; i < 8; i++) {
                attempts.add(executor.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return loginThrottle.recordFailure(employeeId);
                }));
            }
            var outcomes = new ArrayList<LoginThrottleService.FailureResult>();
            for (var attempt : attempts) outcomes.add(attempt.get(30, TimeUnit.SECONDS));
            assertThat(outcomes).filteredOn(LoginThrottleService.FailureResult::alreadyRestricted).hasSize(3);
            assertThat(outcomes).filteredOn(result -> !result.alreadyRestricted()
                    && result.newRestriction().equals(java.util.Optional.of(Duration.ofMinutes(1)))).hasSize(1);
            assertThat(jdbc.queryForObject("SELECT failed_attempts FROM employee_login_throttles WHERE employee_id = ?",
                    Integer.class, bytes(employeeId))).isEqualTo(5);
        }
    }

    @Test
    void fourthConcurrentSessionIsRejectedWithoutEvictingExistingSessions() throws Exception {
        UUID employeeId = insertEmployee();
        CyclicBarrier barrier = new CyclicBarrier(4);
        var executor = Executors.newFixedThreadPool(4);
        try {
            List<java.util.concurrent.Future<Boolean>> attempts = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                attempts.add(executor.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    try {
                        sessions.create(employeeId, 0);
                        return true;
                    } catch (SessionLimitExceededException exception) {
                        return false;
                    }
                }));
            }
            List<Boolean> outcomes = new ArrayList<>();
            for (var attempt : attempts) outcomes.add(attempt.get(30, TimeUnit.SECONDS));
            assertThat(outcomes).containsExactlyInAnyOrder(true, true, true, false);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM authentication_sessions WHERE employee_id = ? "
                    + "AND revoked_at IS NULL", Integer.class, bytes(employeeId))).isEqualTo(3);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void refreshRotationAndReplayRevokesTheWholeSession() {
        UUID employeeId = insertEmployee();
        var original = sessions.create(employeeId, 0);
        var replacement = rotations.rotate(original.refreshToken());
        assertThat(replacement.rawToken()).isNotEqualTo(original.refreshToken());
        assertThat(sessions.isCurrent(original.sessionId(), employeeId, 0)).isTrue();

        assertThatThrownBy(() -> rotations.rotate(original.refreshToken()))
                .isInstanceOf(InvalidAuthenticationException.class)
                .hasMessage("Authentication failed.");
        assertThat(sessions.isCurrent(original.sessionId(), employeeId, 0)).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_tokens WHERE session_id = ?", Integer.class,
                bytes(original.sessionId()))).isEqualTo(2);
    }

    @Test
    void refreshReplayRevocationSurvivesCallerRollback() {
        UUID employeeId = insertEmployee();
        var original = sessions.create(employeeId, 0);
        var replacement = rotations.rotate(original.refreshToken());
        var caller = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> caller.executeWithoutResult(status -> rotations.rotate(original.refreshToken())))
                .isInstanceOf(InvalidAuthenticationException.class);
        assertThat(sessions.isCurrent(original.sessionId(), employeeId, 0)).isFalse();
        assertThatThrownBy(() -> rotations.rotate(replacement.rawToken()))
                .isInstanceOf(InvalidAuthenticationException.class);
    }

    @Test
    void refreshReplacementMustStayWithinItsSessionFamilyAndConsumedRowsMustLink() {
        UUID firstEmployee = insertEmployee();
        UUID secondEmployee = insertEmployee();
        var firstSession = sessions.create(firstEmployee, 0);
        var secondSession = sessions.create(secondEmployee, 0);
        byte[] firstHash = refreshSecrets.hash(firstSession.refreshToken());
        byte[] secondHash = refreshSecrets.hash(secondSession.refreshToken());
        byte[] firstTokenId = jdbc.queryForObject("SELECT id FROM refresh_tokens WHERE token_hash = ?", byte[].class, firstHash);
        byte[] secondTokenId = jdbc.queryForObject("SELECT id FROM refresh_tokens WHERE token_hash = ?", byte[].class, secondHash);

        assertThatThrownBy(() -> jdbc.update("UPDATE refresh_tokens SET consumed_at = created_at, replaced_by = ? "
                        + "WHERE id = ?", secondTokenId, firstTokenId))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE refresh_tokens SET consumed_at = created_at WHERE id = ?",
                        firstTokenId))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test
    void concurrentRefreshSerializesAndReplayRevokesTheFamily() throws Exception {
        UUID employeeId = insertEmployee();
        var original = sessions.create(employeeId, 0);
        CyclicBarrier barrier = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> rotateAtBarrier(barrier, original.refreshToken()));
            var second = executor.submit(() -> rotateAtBarrier(barrier, original.refreshToken()));
            List<Boolean> outcomes = List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
            assertThat(outcomes).containsExactlyInAnyOrder(true, false);
            assertThat(sessions.isCurrent(original.sessionId(), employeeId, 0)).isFalse();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void idleAbsoluteRevokedAndDeactivatedSessionsAreDenied() {
        UUID employeeId = insertEmployee();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-03T12:00:00Z"));
        AuthenticationSessionStore store = new AuthenticationSessionStore(jdbc, clock);
        UUID sessionId = UUID.randomUUID();
        UUID tokenId = UUID.randomUUID();
        RefreshTokenSecrets secrets = new RefreshTokenSecrets();
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        String firstToken = secrets.generate();
        transaction.executeWithoutResult(status -> store.create(sessionId, employeeId, 0, tokenId, secrets.hash(firstToken)));
        assertThat(store.isCurrent(sessionId, employeeId, 0)).isTrue();
        clock.advance(Duration.ofMinutes(29));
        assertThat(store.isCurrent(sessionId, employeeId, 0)).isTrue();
        var rotated = transaction.execute(status -> store.rotate(secrets.hash(firstToken), UUID.randomUUID(),
                secrets.hash(secrets.generate())));
        assertThat(rotated.outcome()).isEqualTo(AuthenticationSessionStore.RefreshRotation.Outcome.ROTATED);
        clock.advance(Duration.ofMinutes(1));
        assertThat(store.isCurrent(sessionId, employeeId, 0)).isFalse();

        UUID secondSession = UUID.randomUUID();
        transaction.executeWithoutResult(status -> store.create(secondSession, employeeId, 0, UUID.randomUUID(),
                secrets.hash(secrets.generate())));
        clock.advance(Duration.ofMinutes(29));
        boolean activityRecorded = transaction.execute(status -> store.recordBusinessActivity(secondSession, employeeId, 0));
        assertThat(activityRecorded).isTrue();
        clock.advance(Duration.ofMinutes(29));
        assertThat(store.isCurrent(secondSession, employeeId, 0)).isTrue();
        clock.advance(Duration.ofMinutes(1));
        assertThat(store.isCurrent(secondSession, employeeId, 0)).isFalse();
        boolean revived = transaction.execute(status -> store.recordBusinessActivity(secondSession, employeeId, 0));
        assertThat(revived).isFalse();

        UUID thirdSession = UUID.randomUUID();
        transaction.executeWithoutResult(status -> store.create(thirdSession, employeeId, 0, UUID.randomUUID(),
                secrets.hash(secrets.generate())));
        clock.advance(Duration.ofHours(8).minusMinutes(1));
        jdbc.update("UPDATE authentication_sessions SET last_activity_at = ? WHERE id = ?",
                java.sql.Timestamp.from(clock.instant()), bytes(thirdSession));
        assertThat(store.isCurrent(thirdSession, employeeId, 0)).isTrue();
        clock.advance(Duration.ofMinutes(1));
        assertThat(store.isCurrent(thirdSession, employeeId, 0)).isFalse();
        UUID manuallyRevoked = UUID.randomUUID();
        transaction.executeWithoutResult(status -> store.create(manuallyRevoked, employeeId, 0, UUID.randomUUID(),
                secrets.hash(secrets.generate())));
        jdbc.update("UPDATE authentication_sessions SET revoked_at = CURRENT_TIMESTAMP(6), revoke_reason = 'ADMIN' WHERE id = ?",
                bytes(manuallyRevoked));
        assertThat(store.isCurrent(manuallyRevoked, employeeId, 0)).isFalse();

        UUID fourthSession = UUID.randomUUID();
        transaction.executeWithoutResult(status -> store.create(fourthSession, employeeId, 0, UUID.randomUUID(),
                secrets.hash(secrets.generate())));
        int revoked = transaction.execute(status -> store.revokeAllForEmployee(employeeId,
                SessionRevocationReason.ACCOUNT_DEACTIVATED));
        assertThat(revoked).isEqualTo(4);
        assertThat(store.isCurrent(fourthSession, employeeId, 0)).isFalse();
        var current = sessions.create(employeeId, 0);
        assertThat(sessions.isCurrent(current.sessionId(), employeeId, 0)).isTrue();
        jdbc.update("UPDATE employees SET lifecycle_status = 'DEACTIVATED' WHERE id = ?", bytes(employeeId));
        assertThat(sessions.isCurrent(current.sessionId(), employeeId, 0)).isFalse();
        assertThatThrownBy(() -> rotations.rotate(current.refreshToken())).isInstanceOf(InvalidAuthenticationException.class);
    }

    @Test
    void anAuthorizationVersionChangeInvalidatesBothSessionAndRefreshToken() {
        UUID employeeId = insertEmployee();
        var current = sessions.create(employeeId, 0);
        assertThat(sessions.isCurrent(current.sessionId(), employeeId, 0)).isTrue();

        jdbc.update("UPDATE employees SET authorization_version = 1 WHERE id = ?", bytes(employeeId));
        assertThat(sessions.isCurrent(current.sessionId(), employeeId, 0)).isFalse();
        assertThatThrownBy(() -> rotations.rotate(current.refreshToken())).isInstanceOf(InvalidAuthenticationException.class);
    }

    private UUID insertEmployee() {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8).toUpperCase();
        jdbc.update("INSERT INTO employees (id, employee_code, email, first_name, lifecycle_status) VALUES (?, ?, ?, ?, 'ACTIVE')",
                bytes(id), "SF-AUTH-" + suffix, "auth-" + id + "@stockflow.test", "Auth test");
        return id;
    }

    private boolean rotateAtBarrier(CyclicBarrier barrier, String token) throws Exception {
        barrier.await(10, TimeUnit.SECONDS);
        try {
            rotations.rotate(token);
            return true;
        } catch (InvalidAuthenticationException exception) {
            return false;
        }
    }

    private static String uniquePeer() {
        UUID value = UUID.randomUUID();
        return "10." + ((value.getMostSignificantBits() >>> 16) & 255) + "."
                + ((value.getMostSignificantBits() >>> 8) & 255) + "." + (value.getMostSignificantBits() & 255);
    }

    private static byte[] bytes(UUID value) {
        return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
    }

    private static final class MutableClock extends Clock {
        private Instant now;
        MutableClock(Instant now) { this.now = now; }
        void advance(Duration duration) { now = now.plus(duration); }
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
