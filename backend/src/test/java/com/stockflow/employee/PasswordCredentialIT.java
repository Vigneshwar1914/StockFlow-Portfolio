package com.stockflow.employee;

import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

import java.nio.ByteBuffer;
import java.time.Duration;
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
class PasswordCredentialIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordCredentialService credentialService;
    @Autowired EmployeeCredentialRepository credentials;
    @Autowired ObjectMapper objectMapper;

    @Test
    @Transactional
    void pendingEmployeesHaveNoCredentialAndCannotMatchOrInitializeOne() {
        UUID employeeId = insertEmployee("PENDING_ACTIVATION");

        assertThat(credentialService.matchesForActiveUnlockedEmployee(employeeId, "a long enough password" )).isFalse();
        assertThatThrownBy(() -> credentialService.initializeActiveEmployee(employeeId, "a long enough password"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Credentials can only be assigned to active employees.");
        assertThat(countCredentials(employeeId)).isZero();
    }

    @Test
    @Transactional
    void activeEmployeeCredentialIsHashedAndUnavailableAfterLockOrDeactivation() {
        UUID employeeId = insertEmployee("ACTIVE");
        String rawPassword = "  Correct horse and 😀 cart  ";
        credentialService.initializeActiveEmployee(employeeId, rawPassword);

        String hash = jdbc.queryForObject("SELECT password_hash FROM employee_credentials WHERE employee_id = ?",
                String.class, bytes(employeeId));
        assertThat(hash).startsWith(EmployeeCredential.ARGON2ID_PREFIX).doesNotContain(rawPassword);
        assertThat(credentialService.matchesForActiveUnlockedEmployee(employeeId, rawPassword)).isTrue();
        assertThat(credentialService.matchesForActiveUnlockedEmployee(employeeId, rawPassword.strip())).isFalse();
        assertThat(credentialService.matchesForActiveUnlockedEmployee(employeeId, "wrong password value" )).isFalse();

        jdbc.update("UPDATE employees SET account_locked = TRUE WHERE id = ?", bytes(employeeId));
        assertThat(credentialService.matchesForActiveUnlockedEmployee(employeeId, rawPassword)).isFalse();
        jdbc.update("UPDATE employees SET account_locked = FALSE, lifecycle_status = 'DEACTIVATED' WHERE id = ?", bytes(employeeId));
        assertThat(credentialService.matchesForActiveUnlockedEmployee(employeeId, rawPassword)).isFalse();
        assertThat(countCredentials(employeeId)).isEqualTo(1);
    }

    @Test
    @Transactional
    void credentialHashCannotBeSerializedAndDatabaseRejectsPlaintext() throws Exception {
        UUID employeeId = insertEmployee("ACTIVE");
        String rawPassword = "This password is not stored";
        credentialService.initializeActiveEmployee(employeeId, rawPassword);
        String hash = jdbc.queryForObject("SELECT password_hash FROM employee_credentials WHERE employee_id = ?",
                String.class, bytes(employeeId));

        EmployeeCredential credential = credentials.findById(employeeId).orElseThrow();
        String json = objectMapper.writeValueAsString(credential);
        assertThat(json).doesNotContain(hash).doesNotContain(rawPassword);

        UUID otherEmployeeId = insertEmployee("ACTIVE");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO employee_credentials (employee_id, password_hash) VALUES (?, ?)",
                bytes(otherEmployeeId), rawPassword))
                .hasRootCauseInstanceOf(java.sql.SQLException.class);
    }

    @Test
    @Transactional
    void onlyOneInitialCredentialCanBeStoredForAnEmployee() {
        UUID employeeId = insertEmployee("ACTIVE");
        credentialService.initializeActiveEmployee(employeeId, "First secure password");

        assertThatThrownBy(() -> credentialService.initializeActiveEmployee(employeeId, "Second secure password"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("An employee credential already exists.");
        assertThat(countCredentials(employeeId)).isEqualTo(1);
    }

    @Test
    @Transactional
    void databaseAllowsSecureArgon2idCostParameterUpgrades() {
        UUID employeeId = insertEmployee("ACTIVE");
        String rawPassword = "Secure password parameter upgrade";
        String upgradedHash = new Argon2PasswordEncoder(16, 32, 2, 32 * 1024, 3).encode(rawPassword);

        jdbc.update("INSERT INTO employee_credentials (employee_id, password_hash) VALUES (?, ?)",
                bytes(employeeId), upgradedHash);

        assertThat(upgradedHash).startsWith("$argon2id$v=19$m=32768,t=3,p=2$");
        assertThat(countCredentials(employeeId)).isEqualTo(1);
    }

    @Test
    void concurrentInitializationsNeverReplaceTheWinningCredential() throws Exception {
        UUID employeeId = insertEmployee("ACTIVE");
        String firstPassword = "First concurrent secure password";
        String secondPassword = "Second concurrent secure password";
        CyclicBarrier startTogether = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> initializeAfterBarrier(startTogether, employeeId, firstPassword));
            var second = executor.submit(() -> initializeAfterBarrier(startTogether, employeeId, secondPassword));
            List<Boolean> outcomes = List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));

            assertThat(outcomes).containsExactlyInAnyOrder(true, false);
            assertThat(countCredentials(employeeId)).isEqualTo(1);
            assertThat(credentialService.matchesForActiveUnlockedEmployee(employeeId, firstPassword))
                    .isNotEqualTo(credentialService.matchesForActiveUnlockedEmployee(employeeId, secondPassword));
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(Duration.ofSeconds(5).toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    private boolean initializeAfterBarrier(CyclicBarrier startTogether, UUID employeeId, String rawPassword) throws Exception {
        startTogether.await(10, TimeUnit.SECONDS);
        try {
            credentialService.initializeActiveEmployee(employeeId, rawPassword);
            return true;
        } catch (IllegalStateException exception) {
            if ("An employee credential already exists.".equals(exception.getMessage())) {
                return false;
            }
            throw exception;
        }
    }

    private UUID insertEmployee(String lifecycle) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8).toUpperCase();
        jdbc.update("INSERT INTO employees (id, employee_code, email, first_name, lifecycle_status) VALUES (?, ?, ?, ?, ?)",
                bytes(id), "SF-PWD-" + suffix, "pwd-" + id + "@stockflow.test", "Password test", lifecycle);
        return id;
    }

    private int countCredentials(UUID employeeId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM employee_credentials WHERE employee_id = ?", Integer.class,
                bytes(employeeId));
    }

    private byte[] bytes(UUID value) {
        return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
    }
}
