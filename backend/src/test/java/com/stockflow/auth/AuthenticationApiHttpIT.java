package com.stockflow.auth;

import com.stockflow.employee.PasswordCredentialService;
import com.stockflow.employee.EmployeeManagementService;
import com.stockflow.platform.database.TestDatabaseGuard;
import jakarta.mail.MessagingException;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Base64;
import java.util.EnumSet;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.ssl.enabled=false", "server.address=127.0.0.1",
                "management.server.address=127.0.0.1", "management.server.port=0"})
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import({AuthenticationApiHttpIT.ErrorDispatchProbeConfiguration.class,
        AuthenticationApiHttpIT.UnexpectedErrorController.class})
class AuthenticationApiHttpIT {
    private static final KeyFiles KEYS = KeyFiles.create();
    private static final String PASSWORD = "valid unique HTTP integration phrase";
    private static final String BROWSER_ORIGIN = "https://localhost:4200";
    private static final UUID RECRUITER_ID = UUID.randomUUID();
    private static final UUID RECRUITER_WAREHOUSE_ONE = UUID.randomUUID();
    private static final UUID RECRUITER_WAREHOUSE_TWO = UUID.randomUUID();

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry properties) {
        properties.add("stockflow.auth.jwt.enabled", () -> "true");
        properties.add("stockflow.auth.jwt.private-key-location", () -> KEYS.privateKey().toUri().toString());
        properties.add("stockflow.auth.jwt.public-key-location", () -> KEYS.publicKey().toUri().toString());
        properties.add("stockflow.auth.jwt.key-id", () -> "stockflow-http-it-key");
        properties.add("stockflow.auth.jwt.issuer", () -> "https://stockflow.test");
        properties.add("stockflow.auth.jwt.audience", () -> "stockflow-http-it");
        properties.add("stockflow.auth.allowed-origins", () -> BROWSER_ORIGIN);
        properties.add("stockflow.auth.recruiter.enabled", () -> "true");
        properties.add("stockflow.auth.recruiter.employee-id", RECRUITER_ID::toString);
        properties.add("stockflow.auth.recruiter.warehouse-ids", () -> RECRUITER_WAREHOUSE_ONE + "," + RECRUITER_WAREHOUSE_TWO);
    }

    @LocalServerPort int port;
    @LocalManagementPort int managementPort;
    @MockitoBean(enforceOverride = true) JavaMailSenderImpl mailSender;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordCredentialService credentials;
    @Autowired EmployeeManagementService employeeManagement;
    @Autowired JwtDecoder jwtDecoder;
    @Autowired JwtEncoder jwtEncoder;
    @Autowired RefreshTokenSecrets tokenSecrets;
    @Autowired ErrorDispatchProbe errorDispatchProbe;

    private final HttpClient client = HttpClient.newHttpClient();
    private UUID employeeId;
    private String email;
    private String recruiterEmail;
    private String csrfToken;
    private String csrfCookie;

    @BeforeEach
    void createEmployeeAndFetchCsrf() throws Exception {
        errorDispatchProbe.reset();
        employeeId = UUID.randomUUID();
        email = "http-" + employeeId + "@stockflow.test";
        String code = "SF-HTTP-" + employeeId.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees (id, employee_code, email, first_name, lifecycle_status) "
                        + "VALUES (?, ?, ?, 'HTTP test', 'ACTIVE')",
                bytes(employeeId), code, email);
        credentials.initializeActiveEmployee(employeeId, PASSWORD);

        HttpResponse<String> response = client.send(HttpRequest.newBuilder(uri("/api/auth/csrf")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        var body = tools.jackson.databind.json.JsonMapper.builder().build().readTree(response.body());
        csrfToken = body.get("token").asString();
        csrfCookie = response.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith("XSRF-TOKEN="))
                .findFirst().orElseThrow().split(";", 2)[0];
    }

    @AfterEach
    void removeRecruiterFixture() {
        jdbc.update("DELETE FROM global_grant_audit WHERE employee_id=? OR grant_id IN "
                + "(SELECT id FROM employee_global_grants WHERE employee_id=?)", bytes(RECRUITER_ID), bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM employee_global_grants WHERE employee_id=?", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM account_action_tokens WHERE employee_id=?", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM employee_profile_preferences WHERE employee_id=?", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM employee_login_throttles WHERE employee_id=?", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM refresh_tokens WHERE session_id IN (SELECT id FROM authentication_sessions WHERE employee_id=?)", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM authentication_sessions WHERE employee_id=?", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id=?", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM employee_warehouse_assignments WHERE employee_id=?", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM employee_credentials WHERE employee_id=?", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM employees WHERE id=?", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM warehouses WHERE id IN (?,?)", bytes(RECRUITER_WAREHOUSE_ONE), bytes(RECRUITER_WAREHOUSE_TWO));
    }

    @Test
    void anonymousActuatorHealthIsAvailableOnlyOnTheManagementListener() throws Exception {
        assertThat(managementPort).isNotEqualTo(port);
        assertThat(get(uri("/actuator/health")).statusCode()).isEqualTo(401);
        assertThat(get(uri("/api/products")).statusCode()).isEqualTo(401);

        var response = get(managementUri("/actuator/health"));
        assertThat(response.statusCode()).isEqualTo(200);
        assertHealthSummary(response, "UP");
        assertThat(response.headers().firstValue("X-Frame-Options")).contains("DENY");
    }

    @Test
    void unavailableSmtpReturnsDownWithoutDetailsWhileApplicationHealthStaysUp() throws Exception {
        doThrow(new MessagingException("private SMTP diagnostic")).when(mailSender).testConnection();

        var response = get(managementUri("/actuator/health"));
        assertThat(response.statusCode()).isEqualTo(503);
        assertHealthSummary(response, "DOWN");

        var applicationHealth = get(uri("/health"));
        assertThat(applicationHealth.statusCode()).isEqualTo(200);
        assertThat(applicationHealth.body()).isEqualTo("{\"status\":\"UP\"}");
    }

    @Test
    void otherActuatorPathsAndMethodsRemainDenied() throws Exception {
        String token = accessToken(login());
        for (String path : List.of("/actuator", "/actuator/health/", "/actuator/health/mail",
                "/actuator/health/readiness", "/actuator/info", "/actuator/env", "/actuator/metrics")) {
            assertThat(get(managementUri(path)).statusCode()).as(path).isEqualTo(401);
            var authenticated = HttpRequest.newBuilder(managementUri(path))
                    .header("Authorization", "Bearer " + token).GET().build();
            assertThat(client.send(authenticated, HttpResponse.BodyHandlers.discarding()).statusCode())
                    .as(path).isEqualTo(403);
        }
        var head = HttpRequest.newBuilder(managementUri("/actuator/health")).HEAD().build();
        assertThat(client.send(head, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
    }

    private static void assertHealthSummary(HttpResponse<String> response, String expectedStatus) {
        var body = tools.jackson.databind.json.JsonMapper.builder().build().readTree(response.body());
        assertThat(body.get("status").asString()).isEqualTo(expectedStatus);
        assertThat(body.propertyNames()).isSubsetOf("status", "groups");
        if (body.has("groups")) {
            assertThat(body.get("groups").isArray()).isTrue();
            for (var group : body.get("groups")) {
                assertThat(group.asString()).isIn("liveness", "readiness");
            }
        }
    }

    private URI managementUri(String path) {
        return URI.create("http://127.0.0.1:" + managementPort + path);
    }

    private HttpResponse<String> get(URI target) throws Exception {
        return client.send(HttpRequest.newBuilder(target).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void fourthLoginReturnsConflictWithoutCreatingSessionOrTokens() throws Exception {
        List<String> accessTokens = new ArrayList<>();
        for (int index = 0; index < AuthenticationSessionStore.MAX_SESSIONS; index++) {
            HttpResponse<String> login = login();
            assertThat(login.statusCode()).isEqualTo(200);
            String token = tools.jackson.databind.json.JsonMapper.builder().build()
                    .readTree(login.body()).get("accessToken").asString();
            assertThat(jwtDecoder.decode(token).getId()).isNotBlank();
            accessTokens.add(token);
        }
        assertThat(authenticationSessionCount()).isEqualTo(AuthenticationSessionStore.MAX_SESSIONS);

        HttpResponse<String> limited = login();
        var problem = tools.jackson.databind.json.JsonMapper.builder().build().readTree(limited.body());
        boolean hasJsession = limited.headers().allValues("Set-Cookie").stream()
                .anyMatch(value -> value.startsWith("JSESSIONID="));
        boolean hasRefreshCookie = limited.headers().allValues("Set-Cookie").stream()
                .anyMatch(value -> value.startsWith("stockflow_refresh="));

        assertThat(limited.statusCode()).isEqualTo(409);
        assertThat(limited.headers().firstValue("Content-Type").orElse(""))
                .startsWith("application/problem+json");
        assertThat(problem.get("status").asInt()).isEqualTo(409);
        assertThat(problem.get("detail").asString())
                .isEqualTo("The maximum of 3 active sessions has been reached. Sign out of an existing session before trying again.");
        assertThat(limited.body()).doesNotContain("accessToken", "tokenType", PASSWORD, email);
        assertThat(hasJsession).isFalse();
        assertThat(hasRefreshCookie).isFalse();
        assertThat(authenticationSessionCount()).isEqualTo(AuthenticationSessionStore.MAX_SESSIONS);
        assertThat(errorDispatchProbe.errorDispatches()).isZero();
        for (String token : accessTokens) assertThat(currentEmployee(token).statusCode()).isEqualTo(200);
    }

    @Test
    void successfulAuthenticatedApiActivityRefreshesTheIdleTimestamp() throws Exception {
        String token = accessToken(login());
        UUID sessionId = UUID.fromString(jwtDecoder.decode(token).getClaimAsString("sid"));
        jdbc.update("UPDATE authentication_sessions SET created_at = CURRENT_TIMESTAMP(6) - INTERVAL 2 MINUTE, "
                        + "last_activity_at = CURRENT_TIMESTAMP(6) - INTERVAL 2 MINUTE WHERE id = ?",
                bytes(sessionId));
        Instant stale = jdbc.queryForObject("SELECT last_activity_at FROM authentication_sessions WHERE id = ?",
                java.sql.Timestamp.class, bytes(sessionId)).toInstant();

        assertThat(currentEmployee(token).statusCode()).isEqualTo(200);

        Instant refreshed = jdbc.queryForObject("SELECT last_activity_at FROM authentication_sessions WHERE id = ?",
                java.sql.Timestamp.class, bytes(sessionId)).toInstant();
        assertThat(refreshed).isAfter(stale);
    }

    @Test
    void recruiterIdleTimeoutRejectsExistingAccessAndRefresh() throws Exception {
        createRecruiterFixture();
        HttpResponse<String> login = login();
        String access = accessToken(login);
        String refresh = login.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith("stockflow_refresh="))
                .findFirst().orElseThrow().split(";", 2)[0].substring("stockflow_refresh=".length());
        UUID session = UUID.fromString(jwtDecoder.decode(access).getClaimAsString("sid"));
        jdbc.update("UPDATE authentication_sessions SET created_at=CURRENT_TIMESTAMP(6)-INTERVAL 20 MINUTE, "
                        + "last_activity_at=CURRENT_TIMESTAMP(6)-INTERVAL 20 MINUTE WHERE id=?", bytes(session));

        assertThat(currentEmployee(access).statusCode()).isEqualTo(401);
        assertThat(postRefresh(refresh).statusCode()).isEqualTo(401);
    }

    @Test
    void recruiterSessionCapIsTenAndSerializesConcurrentLogins() throws Exception {
        createRecruiterFixture();
        List<CompletableFuture<HttpResponse<String>>> attempts = new ArrayList<>();
        for (int index = 0; index < 12; index++) attempts.add(postLoginAsync(PASSWORD));
        CompletableFuture.allOf(attempts.toArray(CompletableFuture[]::new)).join();
        List<Integer> statuses = attempts.stream().map(CompletableFuture::join).map(HttpResponse::statusCode).toList();

        assertThat(statuses.stream().filter(status -> status == 200).count()).isEqualTo(10);
        assertThat(statuses.stream().filter(status -> status == 409).count()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM authentication_sessions WHERE employee_id=?", Integer.class,
                bytes(RECRUITER_ID))).isEqualTo(10);
        assertThat(jdbc.queryForObject("SELECT MIN(TIMESTAMPDIFF(SECOND,created_at,absolute_expires_at)) "
                + "FROM authentication_sessions WHERE employee_id=?", Integer.class, bytes(RECRUITER_ID))).isEqualTo(3600);
    }

    @Test
    void superAdminLockImmediatelyRejectsRecruiterAccessAndRefreshTokens() throws Exception {
        createRecruiterFixture();
        HttpResponse<String> recruiterLogin = login();
        String recruiterAccess = accessToken(recruiterLogin);
        String recruiterRefresh = recruiterLogin.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith("stockflow_refresh="))
                .findFirst().orElseThrow().split(";", 2)[0].substring("stockflow_refresh=".length());
        UUID recruiterSession = UUID.fromString(jwtDecoder.decode(recruiterAccess).getClaimAsString("sid"));

        UUID administratorSession = UUID.randomUUID();
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",
                bytes(UUID.randomUUID()), bytes(employeeId));
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,created_at,"
                        + "last_activity_at,absolute_expires_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6),"
                        + "CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR)",
                bytes(administratorSession), bytes(employeeId));
        Jwt adminPrincipal = Jwt.withTokenValue("synthetic-admin-token").header("alg", "RS256")
                .subject(employeeId.toString()).claim("sid", administratorSession.toString())
                .claim("authorization_version", 0L).build();

        assertThat(currentEmployee(recruiterAccess).statusCode()).isEqualTo(200);
        employeeManagement.setLocked(adminPrincipal, RECRUITER_ID, true);

        assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM authentication_sessions WHERE id=?",
                Boolean.class, bytes(recruiterSession))).isTrue();
        assertThat(currentEmployee(recruiterAccess).statusCode()).isEqualTo(401);
        assertThat(postRefresh(recruiterRefresh).statusCode()).isEqualTo(401);
    }

    @Test
    void recruiterActivityRequiresRecentInteractionAndWritesAtMostOncePerMinute() throws Exception {
        createRecruiterFixture();
        String token = accessToken(login());
        UUID sessionId = UUID.fromString(jwtDecoder.decode(token).getClaimAsString("sid"));
        jdbc.update("UPDATE authentication_sessions SET created_at=CURRENT_TIMESTAMP(6)-INTERVAL 2 MINUTE, "
                + "last_activity_at=CURRENT_TIMESTAMP(6)-INTERVAL 2 MINUTE WHERE id=?", bytes(sessionId));
        Instant stale = jdbc.queryForObject("SELECT last_activity_at FROM authentication_sessions WHERE id=?",
                java.sql.Timestamp.class, bytes(sessionId)).toInstant();

        assertThat(getWithToken("/api/employees/me", token).statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT last_activity_at FROM authentication_sessions WHERE id=?",
                java.sql.Timestamp.class, bytes(sessionId)).toInstant()).isEqualTo(stale);

        // Parallel successful requests share a session, including when the minute cutoff is reached.
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(6)) {
            for (int round = 0; round < 6; round++) {
                var start = new java.util.concurrent.CyclicBarrier(6);
                var calls = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
                for (int n = 0; n < 6; n++) {
                    calls.add(pool.submit(() -> {
                        start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                        return getWithActivityToken("/api/employees/me", token).statusCode();
                    }));
                }
                for (var call : calls) assertThat(call.get(20, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(200);
            }
        }
        assertThat(getWithActivityToken("/api/employees/me", token).statusCode()).isEqualTo(200);
        Instant refreshed = jdbc.queryForObject("SELECT last_activity_at FROM authentication_sessions WHERE id=?",
                java.sql.Timestamp.class, bytes(sessionId)).toInstant();
        assertThat(refreshed).isAfter(stale);
        assertThat(getWithActivityToken("/api/employees/me", token).statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT last_activity_at FROM authentication_sessions WHERE id=?",
                java.sql.Timestamp.class, bytes(sessionId)).toInstant()).isEqualTo(refreshed);
    }

    @Test
    void recruiterAccountActionsAreBlockedWhileCurrentSessionLogoutRemainsScoped() throws Exception {
        createRecruiterFixture();
        HttpResponse<String> firstLogin = login();
        HttpResponse<String> secondLogin = login();
        String firstToken = accessToken(firstLogin);
        String secondToken = accessToken(secondLogin);
        String secondSession = jwtDecoder.decode(secondToken).getClaimAsString("sid");

        assertThat(getWithToken("/api/auth/sessions", firstToken).statusCode()).isEqualTo(403);
        assertThat(postWithToken("/api/auth/sessions/" + secondSession, firstToken, true, "DELETE", "").statusCode()).isEqualTo(403);
        assertThat(postWithToken("/api/auth/logout-all", firstToken, true, "POST", "{}").statusCode()).isEqualTo(403);
        assertThat(postWithToken("/api/auth/password-change", firstToken, true, "POST",
                "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"another unique password phrase\"}").statusCode()).isEqualTo(403);
        assertThat(postWithToken("/api/settings/preferences/me", firstToken, false, "PUT",
                "{\"colorScheme\":\"DARK\",\"localeCode\":\"en-IN\",\"expectedVersion\":0}").statusCode()).isEqualTo(403);

        HttpResponse<String> recovery = postPublic("/api/auth/password-reset/requests",
                "{\"email\":\"" + email + "\"}");
        assertThat(recovery.statusCode()).isEqualTo(202);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_action_tokens WHERE employee_id=? "
                + "AND purpose='RESET' AND token_hash IS NOT NULL", Integer.class, bytes(RECRUITER_ID))).isZero();

        String resetToken = tokenSecrets.generate();
        jdbc.update("INSERT INTO account_action_tokens(employee_id,purpose,token_hash,authorization_version,issued_at,expires_at,window_start,issue_count) "
                        + "VALUES(?,'RESET',?,0,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)+INTERVAL 15 MINUTE,CURRENT_TIMESTAMP(6),1)",
                bytes(RECRUITER_ID), tokenSecrets.hash(resetToken));
        assertThat(postPublic("/api/auth/password-reset", "{\"token\":\"" + resetToken
                + "\",\"newPassword\":\"another unique password phrase\"}").statusCode()).isEqualTo(400);
        assertThat(credentials.matchesForActiveUnlockedEmployee(RECRUITER_ID, PASSWORD)).isTrue();

        assertThat(postWithToken("/api/auth/logout", firstToken, true, "POST", "{}").statusCode()).isEqualTo(204);
        assertThat(currentEmployee(firstToken).statusCode()).isEqualTo(401);
        assertThat(currentEmployee(secondToken).statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM authentication_sessions WHERE employee_id=? "
                + "AND revoked_at IS NULL", Integer.class, bytes(RECRUITER_ID))).isOne();

        jdbc.update("DELETE FROM employee_credentials WHERE employee_id=?", bytes(RECRUITER_ID));
        jdbc.update("UPDATE employees SET lifecycle_status='PENDING_ACTIVATION' WHERE id=?", bytes(RECRUITER_ID));
        HttpResponse<String> activationRequest = postPublic("/api/auth/activation/requests", "{\"email\":\"" + email + "\"}");
        assertThat(activationRequest.statusCode()).isEqualTo(202);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_action_tokens WHERE employee_id=? "
                + "AND purpose='ACTIVATION' AND token_hash IS NOT NULL", Integer.class, bytes(RECRUITER_ID))).isZero();
        String activationToken = tokenSecrets.generate();
        jdbc.update("INSERT INTO account_action_tokens(employee_id,purpose,token_hash,authorization_version,issued_at,expires_at,window_start,issue_count) "
                        + "VALUES(?,'ACTIVATION',?,0,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)+INTERVAL 24 HOUR,CURRENT_TIMESTAMP(6),1)",
                bytes(RECRUITER_ID), tokenSecrets.hash(activationToken));
        assertThat(postActivation(activationToken, "another unique password phrase").statusCode()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT lifecycle_status='PENDING_ACTIVATION' FROM employees WHERE id=?",
                Boolean.class, bytes(RECRUITER_ID))).isTrue();
    }

    @Test
    void recruiterFailedPasswordsStayUnderPerSourceLimitingWithoutAccountLockout() throws Exception {
        createRecruiterFixture();
        for (int attempt = 0; attempt < 6; attempt++) assertThat(postLogin("wrong recruiter password", csrfToken).statusCode()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_login_throttles WHERE employee_id=?", Integer.class,
                bytes(RECRUITER_ID))).isZero();
    }

    @Test
    void configuredRecruiterWithAnyGlobalGrantCannotLogIn() throws Exception {
        createRecruiterFixture();
        jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,'AUDITOR',?)",
                bytes(UUID.randomUUID()), bytes(RECRUITER_ID), bytes(employeeId));

        assertThat(postLogin(PASSWORD, csrfToken).statusCode()).isEqualTo(401);
    }

    @Test
    void invalidCredentialsRemain401CsrfFailureRemains403AndDirectErrorRouteIsDenied() throws Exception {
        HttpResponse<String> invalid = postLogin("wrong password", csrfToken);
        assertThat(invalid.statusCode()).isEqualTo(401);
        assertThat(toProblem(invalid).get("detail").asString()).isEqualTo("Authentication failed.");
        assertThat(hasJsession(invalid)).isFalse();

        HttpResponse<String> csrfRejected = postLogin(PASSWORD, "mismatched-csrf-token");
        assertThat(csrfRejected.statusCode()).isEqualTo(403);
        assertThat(toProblem(csrfRejected).get("detail").asString()).isEqualTo("Access is denied.");
        assertThat(hasJsession(csrfRejected)).isFalse();
        assertThat(authenticationSessionCount()).isZero();

        HttpResponse<String> directError = client.send(HttpRequest.newBuilder(uri("/error")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(directError.statusCode()).isEqualTo(401);
        assertThat(toProblem(directError).get("detail").asString()).isEqualTo("Authentication is required.");
        assertThat(hasJsession(directError)).isFalse();
    }

    @Test
    void staleActivationVerifierIsRejectedThenCurrentCodeActivatesAndAllowsNormalLogin() throws Exception {
        jdbc.update("DELETE FROM employee_credentials WHERE employee_id=?", bytes(employeeId));
        jdbc.update("UPDATE employees SET lifecycle_status='PENDING_ACTIVATION' WHERE id=?", bytes(employeeId));

        String staleCode = tokenSecrets.generate();
        jdbc.update("""
                INSERT INTO account_action_tokens(employee_id,purpose,token_hash,authorization_version,issued_at,
                    expires_at,window_start,issue_count)
                VALUES (?,'ACTIVATION',?,0,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)+INTERVAL 24 HOUR,
                    CURRENT_TIMESTAMP(6),1)
                """, bytes(employeeId), tokenSecrets.hash(staleCode));

        // This models a warehouse or role assignment after issuance: rights changes advance the employee version.
        jdbc.update("UPDATE employees SET authorization_version=authorization_version+1 WHERE id=?", bytes(employeeId));
        HttpResponse<String> stale = postActivation(staleCode, "Activation test passphrase 2026!");
        assertThat(stale.statusCode()).isEqualTo(400);
        assertThat(toProblem(stale).get("detail").asString()).isEqualTo("Account request is invalid or expired.");
        assertThat(jdbc.queryForObject("SELECT lifecycle_status FROM employees WHERE id=?", String.class,
                bytes(employeeId))).isEqualTo("PENDING_ACTIVATION");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_credentials WHERE employee_id=?", Integer.class,
                bytes(employeeId))).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_action_tokens WHERE employee_id=? " +
                "AND purpose='ACTIVATION' AND token_hash IS NOT NULL", Integer.class, bytes(employeeId))).isOne();

        String currentCode = tokenSecrets.generate();
        jdbc.update("""
                UPDATE account_action_tokens SET token_hash=?,authorization_version=1,issued_at=CURRENT_TIMESTAMP(6),
                    expires_at=CURRENT_TIMESTAMP(6)+INTERVAL 24 HOUR,window_start=CURRENT_TIMESTAMP(6),issue_count=1
                WHERE employee_id=? AND purpose='ACTIVATION'
                """, tokenSecrets.hash(currentCode), bytes(employeeId));

        String activationPassword = "Activation integration passphrase 2026!";
        HttpResponse<String> activated = postActivation(currentCode, activationPassword);
        assertThat(activated.statusCode()).isEqualTo(204);
        assertThat(activated.body()).isEmpty();
        assertThat(activated.headers().allValues("Set-Cookie")).noneMatch(value -> value.startsWith("stockflow_refresh="));
        assertThat(jdbc.queryForObject("SELECT lifecycle_status FROM employees WHERE id=?", String.class,
                bytes(employeeId))).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_credentials WHERE employee_id=?", Integer.class,
                bytes(employeeId))).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_action_tokens WHERE employee_id=? " +
                "AND purpose='ACTIVATION' AND token_hash IS NOT NULL", Integer.class, bytes(employeeId))).isZero();

        String loginJson = tools.jackson.databind.json.JsonMapper.builder().build().createObjectNode()
                .put("email", email).put("password", activationPassword).toString();
        HttpResponse<String> login = client.send(HttpRequest.newBuilder(uri("/api/auth/login"))
                        .header("API-Version", "1.0").header("Content-Type", "application/json")
                        .header("Cookie", csrfCookie).header("X-XSRF-TOKEN", csrfToken)
                        .POST(HttpRequest.BodyPublishers.ofString(loginJson, StandardCharsets.UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(login.statusCode()).isEqualTo(200);
        String accessToken = accessToken(login);
        HttpResponse<String> current = client.send(HttpRequest.newBuilder(uri("/api/employees/me"))
                        .header("API-Version", "1.0").header("Authorization", "Bearer " + accessToken).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(current.statusCode()).isEqualTo(200);
        assertThat(toProblem(current).get("email").asString()).isEqualTo(email);
        assertThat(authenticationSessionCount()).isEqualTo(1);
    }

    @Test
    void unexpectedApplicationErrorUsesSanitized500OnErrorDispatchWithoutServletSession() throws Exception {
        String token = accessToken(login());
        HttpRequest request = HttpRequest.newBuilder(uri("/api/employees/me/test-error"))
                .header("Authorization", "Bearer " + token).GET().build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.body()).doesNotContain("internal-marker-for-error-test", "IllegalStateException",
                "java.lang", "at com.stockflow", "SELECT", "SQL");
        assertThat(hasJsession(response)).isFalse();
        assertThat(errorDispatchProbe.errorDispatches()).isPositive();
        assertThat(authenticationSessionCount()).isEqualTo(1);
    }

    @Test
    void browserCorsAllowsOnlyTheConfiguredLocalFrontendOrigin() throws Exception {
        HttpRequest allowed = HttpRequest.newBuilder(uri("/api/auth/activation"))
                .header("Origin", BROWSER_ORIGIN)
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "api-version,content-type,x-xsrf-token")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build();
        HttpResponse<String> allowedResponse = client.send(allowed, HttpResponse.BodyHandlers.ofString());
        assertThat(allowedResponse.statusCode()).isEqualTo(200);
        assertThat(allowedResponse.headers().firstValue("Access-Control-Allow-Origin")).contains(BROWSER_ORIGIN);
        assertThat(allowedResponse.headers().firstValue("Access-Control-Allow-Credentials")).contains("true");

        HttpRequest rejected = HttpRequest.newBuilder(uri("/api/auth/activation"))
                .header("Origin", "https://untrusted.example")
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "api-version,content-type,x-xsrf-token")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build();
        HttpResponse<String> rejectedResponse = client.send(rejected, HttpResponse.BodyHandlers.ofString());
        assertThat(rejectedResponse.statusCode()).isEqualTo(403);
        assertThat(rejectedResponse.body()).isEqualTo("Invalid CORS request");
    }

    @Test
    void catalogueRoutesRequireLiveSessionAndGlobalMutationAuthorization() throws Exception {
        String token = accessToken(login());
        HttpRequest unitsRequest = HttpRequest.newBuilder(uri("/api/units"))
                .header("Authorization", "Bearer " + token).GET().build();
        HttpResponse<String> units = client.send(unitsRequest, HttpResponse.BodyHandlers.ofString());
        assertThat(units.statusCode()).isEqualTo(200);
        assertThat(toProblem(units).isArray()).isTrue();
        HttpResponse<String> productList = client.send(HttpRequest.newBuilder(uri("/api/products"))
                        .header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(productList.statusCode()).isEqualTo(200);

        String categorySuffix = employeeId.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        String payload = "{\"code\":\"HTTP-" + categorySuffix + "\",\"name\":\"HTTP category " + categorySuffix + "\"}";
        HttpResponse<String> denied = client.send(HttpRequest.newBuilder(uri("/api/categories"))
                        .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(payload)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(denied.statusCode()).isEqualTo(403);
        assertThat(productMutation(token, null, null, "Unauthorized product").statusCode()).isEqualTo(403);

        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES (?,?,'SUPER_ADMIN')",
                bytes(UUID.randomUUID()), bytes(employeeId));
        HttpResponse<String> created = client.send(HttpRequest.newBuilder(uri("/api/categories"))
                        .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(payload)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(created.statusCode()).isEqualTo(201);
        HttpResponse<String> createdProduct = productMutation(token, null, null, "Bearer-only product");
        assertThat(createdProduct.statusCode()).isEqualTo(201);

        jdbc.update("UPDATE authentication_sessions SET revoked_at=CURRENT_TIMESTAMP(6), revoke_reason='LOGOUT' WHERE employee_id=?",
                bytes(employeeId));
        HttpResponse<String> revoked = categoryMutation(token, csrfCookie, csrfToken);
        assertThat(revoked.statusCode()).isEqualTo(401);
        assertThat(productMutation(token, csrfCookie, csrfToken, "Revoked product").statusCode()).isEqualTo(401);
        assertThat(hasJsession(created)).isFalse();
        assertThat(hasJsession(createdProduct)).isFalse();
    }

    @Test
    void supplierOfferRouteRequiresAuthenticationAndSupplierBusinessAuthorization() throws Exception {
        HttpResponse<String> anonymous = client.send(HttpRequest.newBuilder(uri("/api/supplier-offers")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(anonymous.statusCode()).isEqualTo(401);

        String rolelessToken = accessToken(login());
        HttpResponse<String> roleless = client.send(HttpRequest.newBuilder(uri("/api/supplier-offers"))
                        .header("Authorization", "Bearer " + rolelessToken).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(roleless.statusCode()).isEqualTo(403);

        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES (?,?,'SUPER_ADMIN')",
                bytes(UUID.randomUUID()), bytes(employeeId));
        jdbc.update("UPDATE employees SET authorization_version=authorization_version+1 WHERE id=?", bytes(employeeId));

        String adminToken = accessToken(login());
        HttpResponse<String> authorized = client.send(HttpRequest.newBuilder(uri("/api/supplier-offers"))
                        .header("Authorization", "Bearer " + adminToken).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(authorized.statusCode()).isEqualTo(200);
        assertThat(toProblem(authorized).get("content").isArray()).isTrue();
        assertThat(currentEmployee(rolelessToken).statusCode()).isEqualTo(401);
    }

    @Test
    void supplierMasterAndOfferReadAuthorizationUseDistinctEffectiveGlobalCapabilities() throws Exception {
        String rolelessToken = accessToken(login());
        assertThat(get("/api/suppliers", rolelessToken).statusCode()).isEqualTo(403);
        assertThat(get("/api/supplier-offers", rolelessToken).statusCode()).isEqualTo(403);

        UUID warehouseId = UUID.randomUUID();
        UUID assignmentId = UUID.randomUUID();
        String suffix = employeeId.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)",
                bytes(warehouseId), "AUTH-" + suffix, "Authorization test warehouse");
        jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",
                bytes(assignmentId), bytes(employeeId), bytes(warehouseId));
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,'PROCUREMENT_MANAGER',?,?)",
                bytes(UUID.randomUUID()), bytes(employeeId), bytes(assignmentId), bytes(warehouseId));
        jdbc.update("UPDATE employees SET authorization_version=authorization_version+1 WHERE id=?", bytes(employeeId));
        String warehouseOnlyToken = accessToken(login());
        assertThat(get("/api/suppliers", warehouseOnlyToken).statusCode()).isEqualTo(403);
        assertThat(get("/api/supplier-offers", warehouseOnlyToken).statusCode()).isEqualTo(403);

        jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id=?", bytes(employeeId));
        jdbc.update("DELETE FROM employee_warehouse_assignments WHERE employee_id=?", bytes(employeeId));
        jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?, 'AUDITOR',?)",
                bytes(UUID.randomUUID()), bytes(employeeId), bytes(employeeId));
        jdbc.update("UPDATE employees SET authorization_version=authorization_version+1 WHERE id=?", bytes(employeeId));
        String auditorToken = accessToken(login());

        var profile = toProblem(currentEmployee(auditorToken));
        assertThat(profile.get("roles").isEmpty()).isTrue();
        assertThat(profile.get("globalCapabilities").toString()).contains("CATALOGUE_READ", "COMMERCIAL_READ");
        assertThat(get("/api/suppliers", auditorToken).statusCode()).isEqualTo(200);
        assertThat(get("/api/suppliers/" + UUID.randomUUID(), auditorToken).statusCode()).isEqualTo(404);
        assertThat(get("/api/supplier-offers", auditorToken).statusCode()).isEqualTo(200);

        HttpResponse<String> deniedMutation = client.send(HttpRequest.newBuilder(uri("/api/suppliers"))
                        .header("Authorization", "Bearer " + auditorToken).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(deniedMutation.statusCode()).isEqualTo(403);
    }

    @Test
    void salesManagerCanReadCustomerOptionsWithNullCommercialFields() throws Exception {
        jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,'SALES_MANAGER',?)",
                bytes(UUID.randomUUID()), bytes(employeeId), bytes(employeeId));
        UUID customer = UUID.randomUUID();
        String code = "SF-" + customer;
        jdbc.update("""
                INSERT INTO customers(id,customer_code,legal_name,gstin,payment_terms,
                    billing_line1,billing_city,billing_state,billing_postal_code,
                    shipping_line1,shipping_city,shipping_state,shipping_postal_code,lifecycle_status,created_by,created_at)
                VALUES (?,?, 'HTTP customer',NULL,NULL,'Billing','Pune','Maharashtra','411001',
                    'Shipping','Pune','Maharashtra','411001','ACTIVE',?,CURRENT_TIMESTAMP(6))
                """, bytes(customer), code, bytes(employeeId));
        String token = accessToken(login());
        String snapshot = "SELECT * FROM customers WHERE id=?";
        var before = jdbc.queryForMap(snapshot, bytes(customer));
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        var page = get("/api/sales-orders/customer-options?page=0&size=100", token);
        assertThat(page.statusCode()).isEqualTo(200);
        var body = mapper.readTree(page.body());
        assertThat(body.get("page").asInt()).isZero();
        assertThat(body.get("size").asInt()).isEqualTo(100);

        // A shared verification database can contain more than one page of active customers.
        var match = get("/api/sales-orders/customer-options?search=" + code + "&page=0&size=100", token);
        assertThat(match.statusCode()).isEqualTo(200);
        var option = mapper.readTree(match.body()).get("content").get(0);
        assertThat(option.get("id").asString()).isEqualTo(customer.toString());
        assertThat(option.get("customerCode").asString()).isEqualTo(code);
        assertThat(option.get("legalName").asString()).isEqualTo("HTTP customer");
        assertThat(jdbc.queryForMap(snapshot, bytes(customer))).usingRecursiveComparison().isEqualTo(before);
    }

    @Test
    void customerOptionsDenyEmployeeWithoutSalesCapability() throws Exception {
        assertThat(get("/api/sales-orders/customer-options?page=0&size=100", accessToken(login())).statusCode())
                .isEqualTo(403);
    }

    @Test
    void commercialReadsAllowLiveAuthorizationWithoutChangingProduct() throws Exception {
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES (?,?,'SUPER_ADMIN')",
                bytes(UUID.randomUUID()), bytes(employeeId));
        UUID product = UUID.randomUUID();
        String barcode = "HTTP-" + product.toString().toUpperCase(java.util.Locale.ROOT);
        jdbc.update("""
                INSERT INTO products(id,sku,product_name,lifecycle_status,primary_barcode_type,primary_barcode)
                VALUES (?,?,'HTTP product','DRAFT','INTERNAL',?)
                """, bytes(product), barcode, barcode);
        String token = accessToken(login());
        String snapshot = "SELECT * FROM products WHERE id=?";
        var before = jdbc.queryForMap(snapshot, bytes(product));
        String path = "/api/products/" + product;
        org.junit.jupiter.api.Assertions.assertAll(
                () -> {
                    var lookup = get("/api/products/barcode-lookup?type=INTERNAL&value=" + barcode, token);
                    assertThat(lookup.statusCode()).isEqualTo(200);
                    assertThat(lookup.body()).contains(product.toString());
                },
                () -> assertThat(get(path + "/commercial/price-history", token).statusCode()).isEqualTo(200),
                () -> assertThat(get(path + "/conversions", token).statusCode()).isEqualTo(200),
                () -> assertThat(get(path + "/configuration-history", token).statusCode()).isEqualTo(200),
                () -> assertThat(jdbc.queryForMap(snapshot, bytes(product))).usingRecursiveComparison().isEqualTo(before));
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).header("Authorization", "Bearer " + token).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void categoryMutationRejectsMissingInvalidExpiredAndAmbientCookieCredentials() throws Exception {
        HttpResponse<String> login = login();
        String validToken = accessToken(login);
        String refreshCookie = login.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith("stockflow_refresh="))
                .findFirst().orElseThrow().split(";", 2)[0];

        assertThat(categoryMutation(null, csrfCookie, csrfToken).statusCode()).isEqualTo(401);
        assertThat(categoryMutation(null, csrfCookie + "; " + refreshCookie, csrfToken).statusCode()).isEqualTo(401);
        assertThat(categoryMutation(null, csrfCookie + "; JSESSIONID=ambient-session", csrfToken).statusCode()).isEqualTo(401);
        assertThat(categoryMutation("not.a.valid.jwt", csrfCookie, csrfToken).statusCode()).isEqualTo(401);
        assertThat(categoryMutation(expiredToken(validToken), csrfCookie, csrfToken).statusCode()).isEqualTo(401);
        assertThat(productMutation(null, csrfCookie, csrfToken, "Missing bearer").statusCode()).isEqualTo(401);
        assertThat(productMutation(null, csrfCookie + "; " + refreshCookie, csrfToken, "Refresh cookie only").statusCode()).isEqualTo(401);
        assertThat(productMutation(null, csrfCookie + "; JSESSIONID=ambient-session", csrfToken, "Session cookie only").statusCode()).isEqualTo(401);
        assertThat(productMutation("not.a.valid.jwt", csrfCookie, csrfToken, "Invalid bearer").statusCode()).isEqualTo(401);
        assertThat(productMutation(expiredToken(validToken), csrfCookie, csrfToken, "Expired bearer").statusCode()).isEqualTo(401);
    }

    @Test
    void authenticationSessionAndAccountLifecycleMutationsRetainCsrfProtection() throws Exception {
        String logoutToken = accessToken(login());
        String logoutAllToken = accessToken(login());
        String lifecycleToken = accessToken(login());

        HttpResponse<String> logout = client.send(HttpRequest.newBuilder(uri("/api/auth/logout"))
                        .header("Authorization", "Bearer " + logoutToken).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(logout.statusCode()).isEqualTo(403);
        assertThat(currentEmployee(logoutToken).statusCode()).isEqualTo(200);

        String logoutAllSid = jwtDecoder.decode(logoutAllToken).getClaimAsString("sid");
        HttpResponse<String> sessionRevoke = client.send(HttpRequest.newBuilder(uri("/api/auth/sessions/" + logoutAllSid))
                        .header("Authorization", "Bearer " + logoutToken).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(sessionRevoke.statusCode()).isEqualTo(403);
        assertThat(currentEmployee(logoutAllToken).statusCode()).isEqualTo(200);

        HttpResponse<String> logoutAll = client.send(HttpRequest.newBuilder(uri("/api/auth/logout-all"))
                        .header("Authorization", "Bearer " + logoutAllToken).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(logoutAll.statusCode()).isEqualTo(403);
        assertThat(currentEmployee(logoutAllToken).statusCode()).isEqualTo(200);

        String sid = jwtDecoder.decode(lifecycleToken).getClaimAsString("sid");
        HttpResponse<String> passwordChange = client.send(HttpRequest.newBuilder(uri("/api/auth/password-change"))
                        .header("Authorization", "Bearer " + lifecycleToken).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"currentPassword\":\"" + PASSWORD
                                + "\",\"newPassword\":\"another valid unique phrase\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(passwordChange.statusCode()).isEqualTo(403);
        assertThat(currentEmployee(lifecycleToken).statusCode()).isEqualTo(200);
        assertThat(sid).isNotBlank();
    }

    private HttpResponse<String> categoryMutation(String token, String cookies, String presentedCsrf) throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        String body = "{\"code\":\"AUTH-" + suffix + "\",\"name\":\"Auth test " + suffix + "\"}";
        var request = HttpRequest.newBuilder(uri("/api/categories"))
                .header("Content-Type", "application/json");
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (cookies != null) request.header("Cookie", cookies);
        if (presentedCsrf != null) request.header("X-XSRF-TOKEN", presentedCsrf);
        return client.send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> productMutation(String token, String cookies, String presentedCsrf, String name)
            throws Exception {
        String body = "{\"name\":\"" + name + "\"}";
        var request = HttpRequest.newBuilder(uri("/api/products")).header("Content-Type", "application/json");
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (cookies != null) request.header("Cookie", cookies);
        if (presentedCsrf != null) request.header("X-XSRF-TOKEN", presentedCsrf);
        return client.send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private String expiredToken(String currentToken) {
        var current = jwtDecoder.decode(currentToken);
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer("https://stockflow.test")
                .subject(current.getSubject()).audience(List.of("stockflow-http-it"))
                .id(UUID.randomUUID().toString()).issuedAt(now.minusSeconds(3600)).expiresAt(now.minusSeconds(1800))
                .claim("sid", current.getClaimAsString("sid"))
                .claim("authorization_version", current.getClaim("authorization_version")).build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId("stockflow-http-it-key").build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    private HttpResponse<String> login() throws Exception {
        return postLogin(PASSWORD, csrfToken);
    }

    private void createRecruiterFixture() {
        jdbc.update("DELETE FROM login_ip_windows WHERE ip_hash=?", IpLoginRateLimiter.hashAddress("127.0.0.1"));
        recruiterEmail = "recruiter-" + RECRUITER_ID + "@stockflow.test";
        email = recruiterEmail;
        String code = "SF-REC-" + RECRUITER_ID.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees (id, employee_code, email, first_name, lifecycle_status) "
                        + "VALUES (?, ?, ?, 'Synthetic recruiter', 'ACTIVE')",
                bytes(RECRUITER_ID), code, recruiterEmail);
        credentials.initializeActiveEmployee(RECRUITER_ID, PASSWORD);
        jdbc.update("INSERT INTO warehouses(id,warehouse_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",
                bytes(RECRUITER_WAREHOUSE_ONE), "SF-R1-" + RECRUITER_ID.toString().substring(0, 6).toUpperCase(), "Synthetic Recruiter Warehouse One");
        jdbc.update("INSERT INTO warehouses(id,warehouse_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",
                bytes(RECRUITER_WAREHOUSE_TWO), "SF-R2-" + RECRUITER_ID.toString().substring(0, 6).toUpperCase(), "Synthetic Recruiter Warehouse Two");
        assignAuditor(RECRUITER_WAREHOUSE_ONE);
        assignAuditor(RECRUITER_WAREHOUSE_TWO);
    }

    private void assignAuditor(UUID warehouseId) {
        UUID assignment = UUID.randomUUID();
        jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",
                bytes(assignment), bytes(RECRUITER_ID), bytes(warehouseId));
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) "
                        + "VALUES(?,?,'AUDITOR',?,?)",
                bytes(UUID.randomUUID()), bytes(RECRUITER_ID), bytes(assignment), bytes(warehouseId));
    }

    private CompletableFuture<HttpResponse<String>> postLoginAsync(String password) {
        String json = tools.jackson.databind.json.JsonMapper.builder().build().createObjectNode()
                .put("email", email).put("password", password).toString();
        HttpRequest request = HttpRequest.newBuilder(uri("/api/auth/login"))
                .header("Content-Type", "application/json").header("Cookie", csrfCookie)
                .header("X-XSRF-TOKEN", csrfToken)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8)).build();
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> getWithToken(String path, String token) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).header("Authorization", "Bearer " + token).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> getWithActivityToken(String path, String token) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).header("Authorization", "Bearer " + token)
                        .header("X-StockFlow-User-Activity", "true").GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postWithToken(String path, String token, boolean csrfRequired, String method,
                                                String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).header("Authorization", "Bearer " + token);
        if (csrfRequired) request.header("Cookie", csrfCookie).header("X-XSRF-TOKEN", csrfToken);
        request.header("Content-Type", "application/json");
        return client.send(request.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postPublic(String path, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json")
                        .header("Cookie", csrfCookie).header("X-XSRF-TOKEN", csrfToken)
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postRefresh(String refreshToken) throws Exception {
        return client.send(HttpRequest.newBuilder(uri("/api/auth/refresh"))
                        .header("Content-Type", "application/json")
                        .header("Cookie", csrfCookie + "; stockflow_refresh=" + refreshToken)
                        .header("X-XSRF-TOKEN", csrfToken)
                        .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postLogin(String password, String presentedCsrf) throws Exception {
        String json = tools.jackson.databind.json.JsonMapper.builder().build().createObjectNode()
                .put("email", email).put("password", password).toString();
        HttpRequest request = HttpRequest.newBuilder(uri("/api/auth/login"))
                .header("Content-Type", "application/json")
                .header("Cookie", csrfCookie)
                .header("X-XSRF-TOKEN", presentedCsrf)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postActivation(String code, String newPassword) throws Exception {
        String json = tools.jackson.databind.json.JsonMapper.builder().build().createObjectNode()
                .put("token", code).put("newPassword", newPassword).toString();
        HttpRequest request = HttpRequest.newBuilder(uri("/api/auth/activation"))
                .header("API-Version", "1.0").header("Content-Type", "application/json")
                .header("Origin", BROWSER_ORIGIN)
                .header("Cookie", csrfCookie).header("X-XSRF-TOKEN", csrfToken)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> currentEmployee(String token) throws Exception {
        return client.send(HttpRequest.newBuilder(uri("/api/employees/me"))
                        .header("Authorization", "Bearer " + token).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private int authenticationSessionCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM authentication_sessions WHERE employee_id = ?",
                Integer.class, bytes(employeeId));
    }

    private static String accessToken(HttpResponse<String> response) throws Exception {
        return tools.jackson.databind.json.JsonMapper.builder().build().readTree(response.body())
                .get("accessToken").asString();
    }

    private static tools.jackson.databind.JsonNode toProblem(HttpResponse<String> response) throws Exception {
        return tools.jackson.databind.json.JsonMapper.builder().build().readTree(response.body());
    }

    private static boolean hasJsession(HttpResponse<String> response) {
        return response.headers().allValues("Set-Cookie").stream()
                .anyMatch(value -> value.startsWith("JSESSIONID="));
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private static byte[] bytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    @AfterAll
    static void removeEphemeralKeys() throws Exception {
        KEYS.delete();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ErrorDispatchProbeConfiguration {
        @Bean ErrorDispatchProbe errorDispatchProbe() { return new ErrorDispatchProbe(); }

        @Bean FilterRegistrationBean<Filter> errorDispatchObserver(ErrorDispatchProbe probe) {
            FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
            registration.setFilter((request, response, chain) -> {
                if (request.getDispatcherType() == DispatcherType.ERROR) probe.record();
                chain.doFilter(request, response);
            });
            registration.setDispatcherTypes(EnumSet.of(DispatcherType.ERROR));
            registration.addUrlPatterns("/*");
            registration.setName("testErrorDispatchObserver");
            registration.setOrder(Integer.MIN_VALUE);
            return registration;
        }
    }

    static class ErrorDispatchProbe {
        private final AtomicInteger errorDispatches = new AtomicInteger();
        void record() { errorDispatches.incrementAndGet(); }
        int errorDispatches() { return errorDispatches.get(); }
        void reset() { errorDispatches.set(0); }
    }

    @RestController
    static class UnexpectedErrorController {
        @GetMapping("/api/employees/me/test-error")
        void fail() {
            throw new IllegalStateException("internal-marker-for-error-test");
        }
    }

    private record KeyFiles(Path directory, Path privateKey, Path publicKey) {
        static KeyFiles create() {
            try {
                Path directory = Files.createTempDirectory("stockflow-http-it-keys-");
                var generator = KeyPairGenerator.getInstance("RSA");
                generator.initialize(2048);
                var pair = generator.generateKeyPair();
                Path privateKey = directory.resolve("jwt-private.pem");
                Path publicKey = directory.resolve("jwt-public.pem");
                Files.writeString(privateKey, pem("PRIVATE KEY", pair.getPrivate().getEncoded()), StandardCharsets.US_ASCII);
                Files.writeString(publicKey, pem("PUBLIC KEY", pair.getPublic().getEncoded()), StandardCharsets.US_ASCII);
                return new KeyFiles(directory, privateKey, publicKey);
            } catch (Exception failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
        private static String pem(String label, byte[] bytes) {
            return "-----BEGIN " + label + "-----\n" + Base64.getEncoder().encodeToString(bytes)
                    + "\n-----END " + label + "-----\n";
        }
        void delete() throws Exception {
            Files.deleteIfExists(privateKey);
            Files.deleteIfExists(publicKey);
            Files.deleteIfExists(directory);
        }
    }
}
