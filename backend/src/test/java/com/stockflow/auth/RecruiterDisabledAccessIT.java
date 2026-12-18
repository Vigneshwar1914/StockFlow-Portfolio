package com.stockflow.auth;

import com.stockflow.employee.PasswordCredentialService;
import com.stockflow.platform.database.TestDatabaseGuard;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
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
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.ssl.enabled=false", "server.address=127.0.0.1", "management.server.address=127.0.0.1", "management.server.port=0"})
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RecruiterDisabledAccessIT {
    private static final KeyFiles KEYS = KeyFiles.create();
    private static final UUID RECRUITER_ID = UUID.randomUUID();
    private static final UUID WAREHOUSE_ONE = UUID.randomUUID();
    private static final UUID WAREHOUSE_TWO = UUID.randomUUID();
    private static final String PASSWORD = "synthetic recruiter test passphrase";
    private static final String ORIGIN = "https://localhost:4200";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("stockflow.auth.jwt.enabled", () -> "true");
        registry.add("stockflow.auth.jwt.private-key-location", () -> KEYS.privateKey().toUri().toString());
        registry.add("stockflow.auth.jwt.public-key-location", () -> KEYS.publicKey().toUri().toString());
        registry.add("stockflow.auth.jwt.key-id", () -> "stockflow-recruiter-disabled-it-key");
        registry.add("stockflow.auth.jwt.issuer", () -> "https://stockflow.test");
        registry.add("stockflow.auth.jwt.audience", () -> "stockflow-recruiter-disabled-it");
        registry.add("stockflow.auth.allowed-origins", () -> ORIGIN);
        registry.add("stockflow.auth.recruiter.enabled", () -> "false");
        registry.add("stockflow.auth.recruiter.employee-id", RECRUITER_ID::toString);
        registry.add("stockflow.auth.recruiter.warehouse-ids", () -> WAREHOUSE_ONE + "," + WAREHOUSE_TWO);
    }

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordCredentialService credentials;
    @Autowired JwtEncoder encoder;
    @Autowired RefreshTokenSecrets tokenSecrets;
    @MockitoBean(enforceOverride = true) JavaMailSenderImpl mailSender;
    private final HttpClient client = HttpClient.newHttpClient();
    private UUID sessionId;
    private String accessToken;
    private String refreshToken;
    private String csrfToken;
    private String csrfCookie;

    @BeforeEach
    void createSyntheticExistingSession() throws Exception {
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,'Synthetic recruiter','ACTIVE')",
                bytes(RECRUITER_ID), "SF-DIS-" + RECRUITER_ID.toString().substring(0, 8).toUpperCase(),
                "disabled-" + RECRUITER_ID + "@stockflow.test");
        credentials.initializeActiveEmployee(RECRUITER_ID, PASSWORD);
        addWarehouse(WAREHOUSE_ONE, "DIS1");
        addWarehouse(WAREHOUSE_TWO, "DIS2");
        addAuditor(WAREHOUSE_ONE);
        addAuditor(WAREHOUSE_TWO);

        Instant now = Instant.now();
        sessionId = UUID.randomUUID();
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,created_at,last_activity_at,absolute_expires_at) "
                        + "VALUES(?,?,0,?,?,?)",
                bytes(sessionId), bytes(RECRUITER_ID), java.sql.Timestamp.from(now), java.sql.Timestamp.from(now),
                java.sql.Timestamp.from(now.plusSeconds(3600)));
        refreshToken = tokenSecrets.generate();
        jdbc.update("INSERT INTO refresh_tokens(id,session_id,token_hash,created_at,expires_at) VALUES(?,?,?,?,?)",
                bytes(UUID.randomUUID()), bytes(sessionId), tokenSecrets.hash(refreshToken), java.sql.Timestamp.from(now),
                java.sql.Timestamp.from(now.plusSeconds(3600)));
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer("https://stockflow.test")
                .audience(List.of("stockflow-recruiter-disabled-it")).subject(RECRUITER_ID.toString())
                .issuedAt(now).expiresAt(now.plusSeconds(600)).id(UUID.randomUUID().toString())
                .claim("sid", sessionId.toString()).claim("authorization_version", 0L).build();
        accessToken = encoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.RS256).keyId("stockflow-recruiter-disabled-it-key").build(), claims)).getTokenValue();

        HttpResponse<String> csrf = client.send(HttpRequest.newBuilder(uri("/api/auth/csrf")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(csrf.statusCode()).isEqualTo(200);
        csrfToken = tools.jackson.databind.json.JsonMapper.builder().build().readTree(csrf.body()).get("token").asString();
        csrfCookie = csrf.headers().allValues("Set-Cookie").stream().filter(value -> value.startsWith("XSRF-TOKEN="))
                .findFirst().orElseThrow().split(";", 2)[0];
    }

    @AfterEach
    void removeSyntheticFixture() {
        jdbc.update("DELETE FROM refresh_tokens WHERE session_id IN (SELECT id FROM authentication_sessions WHERE employee_id=?)", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM authentication_sessions WHERE employee_id=?", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id=?", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM employee_warehouse_assignments WHERE employee_id=?", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM employee_credentials WHERE employee_id=?", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM employees WHERE id=?", bytes(RECRUITER_ID));
        jdbc.update("DELETE FROM warehouses WHERE id IN (?,?)", bytes(WAREHOUSE_ONE), bytes(WAREHOUSE_TWO));
    }

    @Test
    void disabledRecruiterRejectsNewLoginRefreshAndPreviouslyIssuedAccessTokens() throws Exception {
        HttpResponse<String> login = client.send(HttpRequest.newBuilder(uri("/api/auth/login"))
                        .header("Content-Type", "application/json").header("Cookie", csrfCookie)
                        .header("X-XSRF-TOKEN", csrfToken)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"email\":\"disabled-" + RECRUITER_ID
                                + "@stockflow.test\",\"password\":\"" + PASSWORD + "\"}", StandardCharsets.UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(login.statusCode()).isEqualTo(401);

        HttpResponse<String> current = client.send(HttpRequest.newBuilder(uri("/api/employees/me"))
                        .header("Authorization", "Bearer " + accessToken).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(current.statusCode()).isEqualTo(401);

        HttpResponse<String> refresh = client.send(HttpRequest.newBuilder(uri("/api/auth/refresh"))
                        .header("Content-Type", "application/json").header("Cookie", csrfCookie + "; stockflow_refresh=" + refreshToken)
                        .header("X-XSRF-TOKEN", csrfToken)
                        .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(refresh.statusCode()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NULL FROM authentication_sessions WHERE id=?", Boolean.class,
                bytes(sessionId))).isTrue();
    }

    private void addWarehouse(UUID warehouse, String suffix) {
        jdbc.update("INSERT INTO warehouses(id,warehouse_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",
                bytes(warehouse), "SF-DIS-" + suffix + "-" + RECRUITER_ID.toString().substring(0, 6).toUpperCase(),
                "Synthetic disabled test warehouse " + suffix);
    }

    private void addAuditor(UUID warehouse) {
        UUID assignment = UUID.randomUUID();
        jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",
                bytes(assignment), bytes(RECRUITER_ID), bytes(warehouse));
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) "
                        + "VALUES(?,?,'AUDITOR',?,?)", bytes(UUID.randomUUID()), bytes(RECRUITER_ID), bytes(assignment), bytes(warehouse));
    }

    private URI uri(String path) { return URI.create("http://127.0.0.1:" + port + path); }
    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }

    @AfterAll
    static void removeEphemeralKeys() throws Exception { KEYS.delete(); }

    private record KeyFiles(Path directory, Path privateKey, Path publicKey) {
        static KeyFiles create() {
            try {
                Path directory = Files.createTempDirectory("stockflow-recruiter-disabled-it-keys-");
                var generator = KeyPairGenerator.getInstance("RSA");
                generator.initialize(2048);
                var pair = generator.generateKeyPair();
                Path privateKey = directory.resolve("jwt-private.pem");
                Path publicKey = directory.resolve("jwt-public.pem");
                Files.writeString(privateKey, pem("PRIVATE KEY", pair.getPrivate().getEncoded()), StandardCharsets.US_ASCII);
                Files.writeString(publicKey, pem("PUBLIC KEY", pair.getPublic().getEncoded()), StandardCharsets.US_ASCII);
                return new KeyFiles(directory, privateKey, publicKey);
            } catch (Exception failure) { throw new ExceptionInInitializerError(failure); }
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
