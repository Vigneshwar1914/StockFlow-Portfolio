package com.stockflow.employee;

import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static com.stockflow.employee.EmployeeAccessStore.bytes;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class AccountLifecycleIT {
    @Autowired AccountLifecycle accounts;
    @Autowired org.springframework.web.context.WebApplicationContext web;
    @Autowired org.springframework.security.web.FilterChainProxy security;
    @Autowired AdministratorMaintenance admins;
    @Autowired JdbcTemplate jdbc;
    @Autowired EmployeeRepository employees;
    @Autowired PasswordCredentialService credentials;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean AccountMail mail;
    @MockitoBean Clock clock;
    Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).plusNanos(987654999);
    String email = UUID.randomUUID() + "@stockflow.test";
    String code = "SF-" + email.substring(0, 8).toUpperCase();
    String password = UUID.randomUUID().toString();

    @BeforeEach void setClock() { when(clock.instant()).thenReturn(now); }

    @Test void bootstrapRollsBackAndConcurrentOperatorsCreateOneAdministrator() throws Exception {
        boolean completed = jdbc.queryForObject("SELECT completed FROM administrator_bootstrap WHERE singleton_id=1", Boolean.class);
        jdbc.update("UPDATE administrator_bootstrap SET completed=FALSE WHERE singleton_id=1");
        try {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                admins.bootstrap(code, email, "Ada", password);
                tx.setRollbackOnly();
            });
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employees WHERE email=?", Integer.class, email)).isZero();
            assertThat(race(() -> admins.bootstrap(code, email, "Ada", password))).isEqualTo(1);
            var id = EmployeeAccessStore.uuid(jdbc.queryForObject("SELECT id FROM employees WHERE email=?", byte[].class, email));
            assertThat(credentials.matchesForActiveUnlockedEmployee(id, password)).isTrue();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_role_assignments WHERE employee_id=? AND role_code='SUPER_ADMIN' AND warehouse_id IS NULL", Integer.class, bytes(id))).isOne();
            assertThatThrownBy(() -> admins.bootstrap("OTHER", "other@stockflow.test", "Other", password)).isInstanceOf(IllegalStateException.class);
        } finally {
            jdbc.update("UPDATE administrator_bootstrap SET completed=? WHERE singleton_id=1", completed);
            jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id IN (SELECT id FROM employees WHERE email=?)", email);
            jdbc.update("DELETE FROM employee_credentials WHERE employee_id IN (SELECT id FROM employees WHERE email=?)", email);
            jdbc.update("DELETE FROM employees WHERE email=?", email);
        }
    }

    @Test void activationChecksPolicySupersessionExpiryAndConcurrentUse() throws Exception {
        UUID id = pending();
        String first = issue(true, 1);
        accounts.requestActivation(email);
        verify(mail, times(1)).send(eq(email), eq(true), anyString());
        advance(60);
        String second = issue(true, 2);
        rejected(true, first);
        advance(86400);
        rejected(true, second);
        String current = issue(true, 3);
        assertThatThrownBy(() -> accounts.activate(current, "short")).isInstanceOf(IllegalArgumentException.class);
        assertThat(race(() -> accounts.activate(current, password))).isOne();
        rejected(true, current);
        assertThat(credentials.matchesForActiveUnlockedEmployee(id, password)).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM authentication_sessions WHERE employee_id=?", Integer.class, bytes(id))).isZero();
    }

    @Test void resetExpiresRollsBackAndRevokesSessionsOnce() throws Exception {
        UUID id = pending();
        accounts.activate(issue(true, 1), password);
        UUID sid = UUID.randomUUID();
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at) VALUES (?,?,0,CURRENT_TIMESTAMP + INTERVAL 8 HOUR)", bytes(sid), bytes(id));
        String first = issue(false, 1);
        advance(900);
        rejected(false, first);
        String current = issue(false, 2);
        String next = UUID.randomUUID().toString();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            accounts.reset(current, next);
            tx.setRollbackOnly();
        });
        assertThat(credentials.matchesForActiveUnlockedEmployee(id, password)).isTrue();
        assertThat(race(() -> accounts.reset(current, next))).isOne();
        assertThat(credentials.matchesForActiveUnlockedEmployee(id, next)).isTrue();
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM authentication_sessions WHERE id=?", Boolean.class, bytes(sid))).isTrue();
        rejected(false, current);
    }

    @Test void rollbackSuppressesMailAndDeactivationInvalidatesOutstandingSecret() {
        UUID id = pending();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            accounts.requestActivation(email);
            tx.setRollbackOnly();
        });
        accounts.requestReset(email);
        accounts.requestReset("missing@stockflow.test");
        verifyNoInteractions(mail);
        String token = issue(true, 1);
        jdbc.update("UPDATE employees SET lifecycle_status='DEACTIVATED',authorization_version=authorization_version+1 WHERE id=?", bytes(id));
        rejected(true, token);
        jdbc.update("UPDATE employees SET lifecycle_status='PENDING_ACTIVATION' WHERE id=?", bytes(id));
        rejected(true, token);
    }

    @Test void issuanceIsBoundedEvenWhenCooldownHasElapsed() {
        pending();
        for (int n = 1; n <= 5; n++) {
            issue(true, n);
            advance(60);
        }
        accounts.requestActivation(email);
        verify(mail, times(5)).send(eq(email), eq(true), anyString());
        advance(3600);
        issue(true, 6);
    }

    @Test void changeRequiresCurrentSessionAndPasswordAndInvalidatesRecovery() {
        UUID id = pending();
        accounts.activate(issue(true, 1), password);
        String token = issue(false, 1);
        UUID sid = UUID.randomUUID();
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at) VALUES (?,?,0,CURRENT_TIMESTAMP + INTERVAL 8 HOUR)", bytes(sid), bytes(id));
        var jwt = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("test").header("alg","RS256")
                .subject(id.toString()).claim("sid",sid.toString()).claim("authorization_version",0L).build();
        String next = UUID.randomUUID().toString();
        assertThatThrownBy(() -> accounts.change(jwt, "incorrect", next)).isInstanceOf(IllegalArgumentException.class);
        accounts.change(jwt, password, next);
        assertThatThrownBy(() -> accounts.change(jwt, next, password)).isInstanceOf(IllegalArgumentException.class);
        rejected(false, token);
        assertThat(credentials.matchesForActiveUnlockedEmployee(id, next)).isTrue();
    }

    @Test void offlineRecoveryRequiresAnExistingActiveAdminAndPreservesLoginRestrictions() {
        UUID id = pending();
        accounts.activate(issue(true, 1), password);
        String next = UUID.randomUUID().toString();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES (?,?,'SUPER_ADMIN')",
                    bytes(UUID.randomUUID()), bytes(id));
            jdbc.update("UPDATE employees SET account_locked=TRUE WHERE id=?", bytes(id));
            jdbc.update("INSERT INTO employee_login_throttles(employee_id,failed_attempts,locked_until) VALUES (?,5,CURRENT_TIMESTAMP + INTERVAL 1 MINUTE)", bytes(id));
            admins.recover(id, next);
            assertThat(credentials.matchesForActiveUnlockedEmployee(id, next)).isTrue();
            assertThat(jdbc.queryForObject("SELECT failed_attempts FROM employee_login_throttles WHERE employee_id=?", Integer.class, bytes(id))).isEqualTo(5);
            tx.setRollbackOnly();
        });
        jdbc.update("UPDATE employees SET account_locked=FALSE WHERE id=?", bytes(id));
        assertThatThrownBy(() -> admins.recover(id, next)).isInstanceOf(IllegalArgumentException.class);
        jdbc.update("UPDATE employees SET lifecycle_status='DEACTIVATED',account_locked=TRUE WHERE id=?", bytes(id));
        assertThatThrownBy(() -> admins.recover(id, next)).isInstanceOf(IllegalArgumentException.class);
        jdbc.update("UPDATE employees SET lifecycle_status='ACTIVE',account_locked=TRUE WHERE id=?", bytes(id));
        jdbc.update("UPDATE employees SET account_locked=FALSE WHERE id=?", bytes(id));
        assertThat(credentials.matchesForActiveUnlockedEmployee(id, password)).isTrue();
    }

    @Test void activationRollbackRestoresPendingStateAndOnlyAVerifierIsStored() throws Exception {
        UUID id = pending();
        String token = issue(true, 1);
        byte[] stored = jdbc.queryForObject("SELECT token_hash FROM account_action_tokens WHERE employee_id=?", byte[].class, bytes(id));
        byte[] expected = java.security.MessageDigest.getInstance("SHA-256").digest(java.util.Base64.getUrlDecoder().decode(token));
        assertThat(java.security.MessageDigest.isEqual(expected, stored)).isTrue();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            accounts.activate(token, password);
            tx.setRollbackOnly();
        });
        assertThat(employees.findById(id).orElseThrow().getLifecycleStatus()).isEqualTo(EmployeeLifecycleStatus.PENDING_ACTIVATION);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_credentials WHERE employee_id=?", Integer.class, bytes(id))).isZero();
        accounts.activate(token, password);
    }

    @Test void recoveryHttpContractAndActualSecurityBoundaryAreConsistent() throws Exception {
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(web).build();
        var secured = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(web).addFilters(security).build();
        var post = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/auth/password-reset/requests")
                .contentType("application/json").content("{\"email\":\"" + email + "\"}");
        var result = org.springframework.test.web.servlet.result.MockMvcResultMatchers.status();
        mvc.perform(post).andExpect(result.isAccepted()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(""));
        pending();
        accounts.activate(issue(true, 1), password);
        mvc.perform(post).andExpect(result.isAccepted()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(""));
        verify(mail).send(eq(email), eq(false), anyString());
        secured.perform(post).andExpect(result.isForbidden());
        secured.perform(post.cookie(new jakarta.servlet.http.Cookie("XSRF-TOKEN", "test-csrf"))
                        .header("X-XSRF-TOKEN", "test-csrf"))
                .andExpect(result.isAccepted());
        secured.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/auth/csrf"))
                .andExpect(result.isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie().exists("XSRF-TOKEN"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.headerName").value("X-XSRF-TOKEN"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
        secured.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/employees"))
                .andExpect(result.isUnauthorized())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().contentTypeCompatibleWith("application/problem+json"));
        secured.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/private"))
                .andExpect(result.isUnauthorized());
        secured.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options("/api/auth/login")
                        .header("Origin", "https://unapproved.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(result.isForbidden())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .doesNotExist("Access-Control-Allow-Origin"));
        secured.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/auth/password-reset/requests")
                        .contentType("application/json").content(new byte[1_048_577]))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isPayloadTooLarge())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .contentTypeCompatibleWith("application/problem+json"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/auth/activation"))
                .andExpect(result.isMethodNotAllowed());
    }

    @Test void activationAndPasswordResetAreUsableThroughTheCsrfProtectedHttpRoutes() throws Exception {
        var secured = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(web).addFilters(security).build();
        UUID id = pending();
        String activation = issue(true, 1);
        var csrf = new jakarta.servlet.http.Cookie("XSRF-TOKEN", "lifecycle-csrf");
        secured.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/auth/activation")
                        .cookie(csrf).header("X-XSRF-TOKEN", "lifecycle-csrf")
                        .contentType("application/json")
                        .content("{\"token\":\"" + activation + "\",\"newPassword\":\"" + password + "\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNoContent());
        assertThat(employees.findById(id).orElseThrow().getLifecycleStatus()).isEqualTo(EmployeeLifecycleStatus.ACTIVE);

        String reset = issue(false, 1);
        String nextPassword = UUID.randomUUID().toString();
        secured.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/auth/password-reset")
                        .cookie(csrf).header("X-XSRF-TOKEN", "lifecycle-csrf")
                        .contentType("application/json")
                        .content("{\"token\":\"" + reset + "\",\"newPassword\":\"" + nextPassword + "\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNoContent());
        assertThat(credentials.matchesForActiveUnlockedEmployee(id, nextPassword)).isTrue();
    }

    @Test void requestObjectsExcludeSecretsFromSerializationAndDiagnostics() {
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        var redeem = new AccountLifecycleController.Redeem(password, password);
        var change = new AccountLifecycleController.Change(password, password);
        for (Object request : new Object[] {redeem, change}) {
            assertThat(request.toString().contains(password)).isFalse();
            assertThat(mapper.valueToTree(request).propertyNames()).isEmpty();
        }
    }

    private UUID pending() { return employees.saveAndFlush(new Employee(code, email, "Test")).getId(); }
    private void advance(long seconds) { now = now.plusSeconds(seconds); when(clock.instant()).thenReturn(now); }
    private String issue(boolean activation, int count) {
        if (activation) accounts.requestActivation(email); else accounts.requestReset(email);
        var capture = ArgumentCaptor.forClass(String.class);
        verify(mail, times(count)).send(eq(email), eq(activation), capture.capture());
        assertThat(capture.getValue().length()).isEqualTo(43);
        return capture.getValue();
    }
    private void rejected(boolean activation, String token) {
        assertThatThrownBy(() -> {
            if (activation) accounts.activate(token, password); else accounts.reset(token, password);
        }).isInstanceOf(IllegalArgumentException.class).hasMessage("Account request is invalid or expired.");
    }
    private int race(Runnable action) throws Exception {
        var barrier = new CyclicBarrier(2);
        Callable<Integer> attempt = () -> {
            barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
            try { action.run(); return 1; }
            catch (IllegalStateException | IllegalArgumentException expected) { return 0; }
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(attempt);
            var second = pool.submit(attempt);
            return first.get(20, java.util.concurrent.TimeUnit.SECONDS) + second.get(20, java.util.concurrent.TimeUnit.SECONDS);
        }
    }
}
