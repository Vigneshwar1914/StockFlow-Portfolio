package com.stockflow.auth;

import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.http.MediaType;
import com.stockflow.employee.PasswordCredentialService;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class AuthenticationApiIT {
    private static final KeyFiles KEYS = KeyFiles.create();
    private static final String PASSWORD = "valid unique password phrase";
    private String email;

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry properties) {
        properties.add("stockflow.auth.jwt.enabled", () -> "true");
        properties.add("stockflow.auth.jwt.private-key-location", () -> KEYS.privateKey().toUri().toString());
        properties.add("stockflow.auth.jwt.public-key-location", () -> KEYS.publicKey().toUri().toString());
        properties.add("stockflow.auth.jwt.key-id", () -> "stockflow-api-test-key");
        properties.add("stockflow.auth.jwt.issuer", () -> "https://stockflow.test");
        properties.add("stockflow.auth.jwt.audience", () -> "stockflow-api-test");
    }

    @Autowired WebApplicationContext web;
    @Autowired FilterChainProxy security;
    @Autowired JwtDecoder jwtDecoder;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordCredentialService credentials;
    MockMvc mvc;
    String remoteAddress;

    @BeforeEach void createActiveEmployee() {
        mvc = MockMvcBuilders.webAppContextSetup(web).addFilters(security).build();
        email = "api-" + UUID.randomUUID() + "@stockflow.test";
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees (id, employee_code, email, first_name, lifecycle_status) VALUES (?,?,?,?, 'ACTIVE')",
                bytes(id), "SF-API-" + suffix, email, "API test");
        credentials.initializeActiveEmployee(id, PASSWORD);
        remoteAddress = "198.18." + ((id.hashCode() >>> 8) & 255) + "." + (id.hashCode() & 255);
    }

    @Test void httpLoginCurrentEmployeeRefreshRotationAndReplayRevocation() throws Exception {
        var login = mvc.perform(post("/api/auth/login").secure(true).with(remote())
                        .cookie(csrfCookie()).header("X-XSRF-TOKEN", "csrf-api-test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(cookie().exists("stockflow_refresh"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andReturn();
        var json = tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(login.getResponse().getContentAsString());
        String accessToken = json.get("accessToken").asString();
        String originalRefresh = login.getResponse().getCookie("stockflow_refresh").getValue();

        mvc.perform(post("/api/auth/refresh").secure(true).with(remote())
                        .cookie(new jakarta.servlet.http.Cookie("stockflow_refresh", originalRefresh)))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/employees/me").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.roles").isArray())
                .andExpect(jsonPath("$.globalCapabilities").isArray())
                .andExpect(jsonPath("$.globalCapabilities").isEmpty());
        mvc.perform(get("/api/auth/sessions").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].currentSession").value(true))
                .andExpect(jsonPath("$[0].sessionId").value(jwtDecoder.decode(accessToken).getClaimAsString("sid")));

        var refreshed = mvc.perform(post("/api/auth/refresh").secure(true).with(remote())
                        .cookie(csrfCookie(), new jakarta.servlet.http.Cookie("stockflow_refresh", originalRefresh))
                        .header("X-XSRF-TOKEN", "csrf-api-test"))
                .andExpect(status().isOk()).andExpect(cookie().exists("stockflow_refresh")).andReturn();
        String rotatedAccess = tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(refreshed.getResponse().getContentAsString()).get("accessToken").asString();
        String rotatedRefresh = refreshed.getResponse().getCookie("stockflow_refresh").getValue();
        assertThat(rotatedRefresh).isNotEqualTo(originalRefresh);
        mvc.perform(post("/api/auth/refresh").secure(true).with(remote())
                        .cookie(csrfCookie(), new jakarta.servlet.http.Cookie("stockflow_refresh", originalRefresh))
                        .header("X-XSRF-TOKEN", "csrf-api-test"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.detail").value("Authentication failed."))
                .andExpect(cookie().maxAge("stockflow_refresh", 0));
        mvc.perform(get("/api/employees/me").header("Authorization", "Bearer " + rotatedAccess))
                .andExpect(status().isUnauthorized());
    }

    @Test void eachValidJwtListsTheSameSessionsAndMarksOnlyItsOwnSessionCurrent() throws Exception {
        Login first = login();
        Login second = login();

        var firstView = listSessions(first.accessToken());
        var secondView = listSessions(second.accessToken());

        assertThat(firstView).hasSize(2);
        assertThat(secondView).hasSize(2);
        assertThat(currentSessionIds(firstView)).containsExactly(first.sessionId());
        assertThat(currentSessionIds(secondView)).containsExactly(second.sessionId());
        assertThat(sessionIds(firstView)).containsExactlyInAnyOrder(first.sessionId(), second.sessionId());
        assertThat(sessionIds(secondView)).containsExactlyInAnyOrder(first.sessionId(), second.sessionId());
    }

    @Test void sessionListingExcludesRevokedAndExpiredSessions() throws Exception {
        Login revoked = login();
        Login expired = login();
        Login current = login();

        mvc.perform(delete("/api/auth/sessions/{sessionId}", revoked.sessionId())
                        .secure(true).with(remote())
                        .header("Authorization", "Bearer " + current.accessToken())
                        .cookie(csrfCookie()).header("X-XSRF-TOKEN", "csrf-api-test"))
                .andExpect(status().isNoContent());
        jdbc.update("UPDATE authentication_sessions SET created_at = CURRENT_TIMESTAMP(6) - INTERVAL 3 SECOND, "
                        + "absolute_expires_at = CURRENT_TIMESTAMP(6) - INTERVAL 1 SECOND WHERE id = ?",
                bytes(expired.sessionId()));

        var listed = listSessions(current.accessToken());

        assertThat(listed).hasSize(1);
        assertThat(sessionIds(listed)).containsExactly(current.sessionId());
        assertThat(currentSessionIds(listed)).containsExactly(current.sessionId());
    }

    private Login login() throws Exception {
        var response = mvc.perform(post("/api/auth/login").secure(true).with(remote())
                        .cookie(csrfCookie()).header("X-XSRF-TOKEN", "csrf-api-test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        String token = tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(response.getResponse().getContentAsString()).get("accessToken").asString();
        return new Login(token, UUID.fromString(jwtDecoder.decode(token).getClaimAsString("sid")));
    }

    private tools.jackson.databind.JsonNode listSessions(String accessToken) throws Exception {
        var response = mvc.perform(get("/api/auth/sessions").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk()).andReturn();
        return tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(response.getResponse().getContentAsString());
    }

    private static List<UUID> sessionIds(tools.jackson.databind.JsonNode sessions) {
        List<UUID> ids = new ArrayList<>();
        sessions.forEach(session -> ids.add(UUID.fromString(session.get("sessionId").asString())));
        return ids;
    }

    private static List<UUID> currentSessionIds(tools.jackson.databind.JsonNode sessions) {
        List<UUID> ids = new ArrayList<>();
        sessions.forEach(session -> {
            if (session.get("currentSession").asBoolean()) ids.add(UUID.fromString(session.get("sessionId").asString()));
        });
        return ids;
    }

    private record Login(String accessToken, UUID sessionId) {
        @Override public String toString() { return "Login[accessToken=redacted, sessionId=redacted]"; }
    }

    @Test void invalidLoginIsGenericAndPasswordChangeRevokesTheLiveSession() throws Exception {
        mvc.perform(post("/api/auth/login").secure(true).with(remote())
                        .cookie(csrfCookie()).header("X-XSRF-TOKEN", "csrf-api-test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"wrong password\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.detail").value("Authentication failed."));

        var login = mvc.perform(post("/api/auth/login").secure(true).with(remote())
                        .cookie(csrfCookie()).header("X-XSRF-TOKEN", "csrf-api-test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        String accessToken = tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(login.getResponse().getContentAsString()).get("accessToken").asString();
        String nextPassword = "another valid unique phrase";
        mvc.perform(post("/api/auth/password-change").secure(true)
                        .header("Authorization", "Bearer " + accessToken)
                        .cookie(csrfCookie()).header("X-XSRF-TOKEN", "csrf-api-test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"" + nextPassword + "\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/employees/me").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isUnauthorized());
    }

    @Test void authenticatedNonAdministratorGetsRfc9457ForbiddenForEmployeeAdministration() throws Exception {
        var login = mvc.perform(post("/api/auth/login").secure(true).with(remote())
                        .cookie(csrfCookie()).header("X-XSRF-TOKEN", "csrf-api-test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        String accessToken = tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(login.getResponse().getContentAsString()).get("accessToken").asString();

        mvc.perform(get("/api/employees").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Access is denied."))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
    }

    private jakarta.servlet.http.Cookie csrfCookie() {
        return new jakarta.servlet.http.Cookie("XSRF-TOKEN", "csrf-api-test");
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor remote() {
        return request -> {
            request.setRemoteAddr(remoteAddress);
            return request;
        };
    }

    private static byte[] bytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    @AfterAll static void removeEphemeralKeys() throws Exception { KEYS.delete(); }

    private record KeyFiles(Path directory, Path privateKey, Path publicKey) {
        static KeyFiles create() {
            try {
                Path directory = Files.createTempDirectory("stockflow-api-test-keys-");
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
