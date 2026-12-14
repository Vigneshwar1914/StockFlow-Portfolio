package com.stockflow.platform.database;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestDatabaseGuardTest {
    @Test
    void nativeIntegrationProfileDefaultsToTheExplicitVerificationSchema() throws IOException {
        try (var input = getClass().getClassLoader().getResourceAsStream("application-test.yml")) {
            assertThat(input).isNotNull();
            String configuration = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(configuration).contains("stockflow_verify");
            assertThat(configuration).doesNotContain("stockflow_test");
        }
    }

    @Test
    void acceptsOnlyTheDedicatedLocalTestSchemaAndAccount() {
        assertThatCode(() -> TestDatabaseGuard.requireSafeTarget(
                "jdbc:mysql://127.0.0.1:3306/stockflow_test?serverTimezone=UTC", "stockflow_test"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsDevelopmentProductionAndUnrelatedTargetsBeforeContextStartup() {
        assertThatThrownBy(() -> TestDatabaseGuard.requireSafeTarget(
                "jdbc:mysql://127.0.0.1:3306/stockflow_local", "stockflow_runtime"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TestDatabaseGuard.requireSafeTarget(
                "jdbc:mysql://db.example.com:3306/stockflow_test", "stockflow_test"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TestDatabaseGuard.requireSafeTarget(
                "jdbc:mysql://127.0.0.1:3306/other_database", "stockflow_test"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requiresTheDedicatedMigratorForTheSameTestSchema() {
        assertThatCode(() -> TestDatabaseGuard.requireSafeTarget(
                "jdbc:mysql://127.0.0.1:3306/stockflow_test", "stockflow_migrator", "stockflow_migrator"))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> TestDatabaseGuard.requireSafeTarget(
                "jdbc:mysql://127.0.0.1:3306/stockflow_test", "stockflow_runtime", "stockflow_migrator"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void acceptsOnlyTheExplicitVerificationSchemaAndDedicatedAccounts() {
        assertThatCode(() -> TestDatabaseGuard.requireSafeTarget(
                "jdbc:mysql://127.0.0.1:3306/stockflow_verify", "stockflow_verify_runtime",
                "stockflow_verify", "stockflow_verify_runtime", "127.0.0.1"))
                .doesNotThrowAnyException();
        assertThatCode(() -> TestDatabaseGuard.requireSafeTarget(
                "jdbc:mysql://127.0.0.1:3306/stockflow_verify", "stockflow_verify_migrator",
                "stockflow_verify", "stockflow_verify_migrator", "127.0.0.1"))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> TestDatabaseGuard.requireSafeTarget(
                "jdbc:mysql://127.0.0.1:3306/stockflow_local", "stockflow_verify_runtime",
                "stockflow_verify", "stockflow_verify_runtime", "127.0.0.1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TestDatabaseGuard.requireSafeTarget(
                "jdbc:mysql://db.example.com:3306/stockflow_verify", "stockflow_verify_runtime",
                "stockflow_verify", "stockflow_verify_runtime", "127.0.0.1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TestDatabaseGuard.requireSafeTarget(
                "jdbc:mysql://localhost:3306/stockflow_verify", "stockflow_verify_runtime",
                "stockflow_verify", "stockflow_verify_runtime", "127.0.0.1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TestDatabaseGuard.requireSafeTarget(
                "jdbc:mysql://127.0.0.1:3306/stockflow_verify", "stockflow_test",
                "stockflow_verify", "stockflow_verify_runtime", "127.0.0.1"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void confirmsConnectedDatabaseIdentityAndPort() {
        assertThatCode(() -> TestDatabaseGuard.requireConnectedIdentity(
                "stockflow_verify", 3306, "stockflow_verify_runtime",
                "stockflow_verify", "stockflow_verify_runtime"))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> TestDatabaseGuard.requireConnectedIdentity(
                "stockflow_local", 3306, "stockflow_verify_runtime",
                "stockflow_verify", "stockflow_verify_runtime"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> TestDatabaseGuard.requireConnectedIdentity(
                "stockflow_verify", 3307, "stockflow_verify_runtime",
                "stockflow_verify", "stockflow_verify_runtime"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> TestDatabaseGuard.requireConnectedIdentity(
                "stockflow_verify", 3306, "stockflow_test",
                "stockflow_verify", "stockflow_verify_runtime"))
                .isInstanceOf(IllegalStateException.class);
    }
}
