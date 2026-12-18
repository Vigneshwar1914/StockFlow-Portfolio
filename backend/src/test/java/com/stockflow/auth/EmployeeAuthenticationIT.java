package com.stockflow.auth;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.SecurityContext;
import com.stockflow.employee.PasswordCredentialService;
import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import java.nio.ByteBuffer;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class EmployeeAuthenticationIT {
    private static final String ISSUER = "https://stockflow.test";
    private static final String AUDIENCE = "stockflow-api";
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordCredentialService credentials;
    @Autowired IpLoginRateLimiter ipLimiter;
    @Autowired EmployeeLoginLookup employees;
    @Autowired LoginThrottleService throttles;
    @Autowired com.stockflow.employee.PasswordHashingService passwords;
    @Autowired DummyPasswordHash dummyHash;
    @Autowired AuthenticationSessionService sessions;
    @Autowired RefreshTokenRotationService rotations;
    @Autowired java.time.Clock clock;
    private JwtKeyConfiguration.AccessTokenIssuer issuer;
    private KeyPair keyPair;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keyPair = generator.generateKeyPair();
        RSAKey key = new RSAKey.Builder((RSAPublicKey) keyPair.getPublic())
                .privateKey((RSAPrivateKey) keyPair.getPrivate()).keyID("integration-test").algorithm(JWSAlgorithm.RS256).build();
        JwtEncoder encoder = new NimbusJwtEncoder(new ImmutableJWKSet<SecurityContext>(new JWKSet(key)));
        issuer = new JwtKeyConfiguration.AccessTokenIssuer(encoder, clock, ISSUER, AUDIENCE, "integration-test");
    }

    @Test
    void successfulLoginUsesNormalizedEmailAndIssuesOnlyRequiredNonSensitiveClaims() {
        UUID employeeId = insertEmployee("ACTIVE");
        String password = "Secure integration test password";
        credentials.initializeActiveEmployee(employeeId, password);
        EmployeeAuthenticationService service = service();

        var issued = service.authenticate("  AUTH-" + employeeId + "@STOCKFLOW.TEST  ", password, request(uniquePeer()));
        JwtDecoder decoder = JwtKeyConfiguration.buildDecoder((RSAPublicKey) keyPair.getPublic(), ISSUER, AUDIENCE,
                JwtKeyConfiguration.sessionStateValidator(sessions));
        var jwt = decoder.decode(issued.accessToken());
        assertThat(jwt.getSubject()).isEqualTo(employeeId.toString());
        assertThat(jwt.getAudience()).containsExactly(AUDIENCE);
        assertThat(jwt.getClaimAsString("sid")).isEqualTo(issued.sessionId().toString());
        assertThat(jwt.getClaimAsString("iss")).isEqualTo(ISSUER);
        assertThat(jwt.getId()).isNotBlank();
        assertThat(jwt.getIssuedAt()).isNotNull();
        assertThat(jwt.getExpiresAt()).isNotNull();
        assertThat(((Number) jwt.getClaim("authorization_version")).longValue()).isZero();
        assertThat(jwt.getClaims()).doesNotContainKeys("email", "first_name", "last_name", "employee_code", "password");
        assertThat(issued.toString()).doesNotContain(issued.accessToken(), issued.refreshToken(), password);
        assertThat(sessions.isCurrent(issued.sessionId(), employeeId, 0)).isTrue();
    }

    @Test
    void currentLogoutImmediatelyRejectsThePreviouslyIssuedJwtAndRefreshToken() {
        UUID employeeId = insertEmployee("ACTIVE");
        String password = "Correct integration password";
        credentials.initializeActiveEmployee(employeeId, password);
        var issued = service().authenticate("auth-" + employeeId + "@stockflow.test", password, request(uniquePeer()));
        JwtDecoder decoder = JwtKeyConfiguration.buildDecoder((RSAPublicKey) keyPair.getPublic(), ISSUER, AUDIENCE,
                JwtKeyConfiguration.sessionStateValidator(sessions));
        var verified = decoder.decode(issued.accessToken());
        sessions.logoutCurrent(verified);
        sessions.logoutCurrent(verified);
        assertThatThrownBy(() -> decoder.decode(issued.accessToken()))
                .isInstanceOf(org.springframework.security.oauth2.jwt.JwtException.class);
        assertThatThrownBy(() -> rotations.rotate(issued.refreshToken())).isInstanceOf(InvalidAuthenticationException.class);
    }

    @Test
    void unknownAndIncorrectCredentialsHaveTheSameGenericFailure() {
        UUID employeeId = insertEmployee("ACTIVE");
        credentials.initializeActiveEmployee(employeeId, "Correct integration password");
        EmployeeAuthenticationService service = service();
        String wrong = "Wrong integration password value";

        assertThatThrownBy(() -> service.authenticate("auth-" + employeeId + "@stockflow.test", wrong, request(uniquePeer())))
                .isInstanceOf(InvalidAuthenticationException.class).hasMessage("Authentication failed.")
                .hasNoCause();
        assertThatThrownBy(() -> service.authenticate("missing@stockflow.test", wrong, request(uniquePeer())))
                .isInstanceOf(InvalidAuthenticationException.class).hasMessage("Authentication failed.")
                .hasNoCause();
    }

    @Test
    void failedAttemptsProgressAndActiveLockoutDoesNotExtendOrIncrement() {
        UUID employeeId = insertEmployee("ACTIVE");
        credentials.initializeActiveEmployee(employeeId, "Correct integration password");
        EmployeeAuthenticationService service = service();
        String email = "auth-" + employeeId + "@stockflow.test";
        String peer = uniquePeer();
        for (int attempt = 1; attempt <= 5; attempt++) {
            assertThatThrownBy(() -> service.authenticate(email, "Wrong integration password", request(peer)))
                    .isInstanceOf(InvalidAuthenticationException.class);
        }
        Instant lockedUntil = jdbc.queryForObject("SELECT locked_until FROM employee_login_throttles WHERE employee_id = ?",
                (rs, row) -> rs.getTimestamp(1).toInstant(), bytes(employeeId));
        assertThatThrownBy(() -> service.authenticate(email, "Wrong integration password", request(peer)))
                .isInstanceOf(InvalidAuthenticationException.class).hasMessage("Authentication failed.");
        assertThat(jdbc.queryForObject("SELECT failed_attempts FROM employee_login_throttles WHERE employee_id = ?",
                Integer.class, bytes(employeeId))).isEqualTo(5);
        Instant currentLockUntil = jdbc.queryForObject("SELECT locked_until FROM employee_login_throttles WHERE employee_id = ?",
                (rs, row) -> rs.getTimestamp(1).toInstant(), bytes(employeeId));
        assertThat(currentLockUntil).isEqualTo(lockedUntil);
    }

    @Test
    void successfulLoginResetsPreviouslyAccumulatedFailures() {
        UUID employeeId = insertEmployee("ACTIVE");
        String password = "Correct integration password";
        credentials.initializeActiveEmployee(employeeId, password);
        EmployeeAuthenticationService service = service();
        for (int attempt = 0; attempt < 4; attempt++) {
            assertThatThrownBy(() -> service.authenticate("auth-" + employeeId + "@stockflow.test",
                    "Wrong integration password", request(uniquePeer()))).isInstanceOf(InvalidAuthenticationException.class);
        }
        assertThat(jdbc.queryForObject("SELECT failed_attempts FROM employee_login_throttles WHERE employee_id = ?",
                Integer.class, bytes(employeeId))).isEqualTo(4);
        service.authenticate("auth-" + employeeId + "@stockflow.test", password, request(uniquePeer()));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_login_throttles WHERE employee_id = ?",
                Integer.class, bytes(employeeId))).isZero();
    }

    @Test
    void pendingLockedAndDeactivatedEmployeesCannotAuthenticate() {
        EmployeeAuthenticationService service = service();
        for (String lifecycle : new String[]{"PENDING_ACTIVATION", "ACTIVE", "DEACTIVATED"}) {
            UUID employeeId = insertEmployee(lifecycle);
            if ("ACTIVE".equals(lifecycle)) jdbc.update("UPDATE employees SET account_locked = TRUE WHERE id = ?", bytes(employeeId));
            assertThatThrownBy(() -> service.authenticate("auth-" + employeeId + "@stockflow.test",
                    "Valid-looking test password", request(uniquePeer()))).isInstanceOf(InvalidAuthenticationException.class)
                    .hasMessage("Authentication failed.");
        }
    }

    private EmployeeAuthenticationService service() {
        return new EmployeeAuthenticationService(ipLimiter, employees, throttles, passwords, dummyHash, sessions, issuer,
                RecruiterAccessPolicy.disabled(jdbc));
    }

    private UUID insertEmployee(String lifecycle) {
        UUID id = UUID.randomUUID();
        String code = "SF-AUTH-" + id.toString().substring(0, 8).toUpperCase();
        jdbc.update("INSERT INTO employees (id, employee_code, email, first_name, lifecycle_status) VALUES (?, ?, ?, ?, ?)",
                bytes(id), code, "auth-" + id + "@stockflow.test", "Auth test", lifecycle);
        return id;
    }

    private static String uniquePeer() {
        int value = UUID.randomUUID().hashCode();
        return "198.18." + ((value >>> 8) & 255) + "." + (value & 255);
    }

    private static org.springframework.mock.web.MockHttpServletRequest request(String socketPeer) {
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setRemoteAddr(socketPeer);
        request.addHeader("X-Forwarded-For", "203.0.113.99");
        return request;
    }

    private static byte[] bytes(UUID value) {
        return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
    }
}
