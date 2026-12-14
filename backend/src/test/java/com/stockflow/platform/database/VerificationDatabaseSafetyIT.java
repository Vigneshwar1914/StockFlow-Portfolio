package com.stockflow.platform.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Read-only preflight for the explicitly provisioned disposable verification schema. */
class VerificationDatabaseSafetyIT {
    @EnabledIfSystemProperty(named = "stockflow.test.scenario", matches = "verification-preflight")
    @Test
    void verifiesGuardedIdentityEmptySchemaAndSchemaOnlyPrivileges() throws Exception {
        try (var context = new GenericApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                    "explicitVerificationTarget", Map.of("stockflow.test.database", "stockflow_verify")));
            new TestDatabaseGuard().initialize(context);

            var environment = context.getEnvironment();
            String url = environment.getRequiredProperty("spring.datasource.url");
            String runtimeUser = environment.getRequiredProperty("spring.datasource.username");
            String runtimePassword = environment.getRequiredProperty("spring.datasource.password");
            String flywayUrl = environment.getRequiredProperty("spring.flyway.url");
            String migrationUser = environment.getRequiredProperty("spring.flyway.user");
            String migrationPassword = environment.getRequiredProperty("spring.flyway.password");

            assertThat(url).startsWith("jdbc:mysql://127.0.0.1:3306/stockflow_verify?");
            assertThat(flywayUrl).isEqualTo(url);
            assertThat(runtimeUser).isEqualTo("stockflow_verify_runtime");
            assertThat(migrationUser).isEqualTo("stockflow_verify_migrator");
            assertThat(runtimePassword).isNotBlank();
            assertThat(migrationPassword).isNotBlank();

            try (Connection runtime = DriverManager.getConnection(url, runtimeUser, runtimePassword)) {
                runtime.setReadOnly(true);
                assertConnectedAs(runtime, "stockflow_verify_runtime");
                assertSchemaIsEmpty(runtime);
                assertSchemaOnlyGrants(runtime, List.of("SELECT", "INSERT", "UPDATE", "DELETE"));
            }
            try (Connection migrator = DriverManager.getConnection(flywayUrl, migrationUser, migrationPassword)) {
                migrator.setReadOnly(true);
                assertConnectedAs(migrator, "stockflow_verify_migrator");
                assertSchemaIsEmpty(migrator);
                assertSchemaOnlyGrants(migrator,
                        List.of("SELECT", "INSERT", "UPDATE", "DELETE", "CREATE", "ALTER", "INDEX", "REFERENCES"));
            }
        }
    }

    private static void assertConnectedAs(Connection connection, String expectedUser) throws Exception {
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(
                        "SELECT DATABASE(), @@port, SUBSTRING_INDEX(CURRENT_USER(), '@', 1)")) {
            assertThat(result.next()).isTrue();
            assertThat(result.getString(1)).isEqualTo("stockflow_verify");
            assertThat(result.getInt(2)).isEqualTo(3306);
            assertThat(result.getString(3)).isEqualTo(expectedUser);
        }
    }

    private static void assertSchemaIsEmpty(Connection connection) throws Exception {
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(
                        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()")) {
            assertThat(result.next()).isTrue();
            assertThat(result.getLong(1)).isZero();
        }
    }

    private static void assertSchemaOnlyGrants(Connection connection, List<String> expectedPrivileges) throws Exception {
        List<String> grants = new ArrayList<>();
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("SHOW GRANTS FOR CURRENT_USER()")) {
            while (result.next()) grants.add(result.getString(1).toUpperCase(java.util.Locale.ROOT));
        }
        assertThat(grants).hasSize(2);
        assertThat(grants).anyMatch(grant -> grant.contains("USAGE ON *.*"));
        String schemaGrant = grants.stream().filter(grant -> grant.contains("ON `STOCKFLOW_VERIFY`.*"))
                .findFirst().orElseThrow(() -> new AssertionError("Expected schema-scoped verification grant."));
        String privilegeList = schemaGrant.substring("GRANT ".length(), schemaGrant.indexOf(" ON `STOCKFLOW_VERIFY`.*"));
        assertThat(List.of(privilegeList.split(", ")))
                .containsExactlyInAnyOrderElementsOf(expectedPrivileges.stream()
                        .map(privilege -> privilege.toUpperCase(java.util.Locale.ROOT)).toList());
        assertThat(grants).allMatch(grant -> grant.contains("USAGE ON *.*")
                || grant.contains("ON `STOCKFLOW_VERIFY`.*"));
        assertThat(grants).allMatch(grant -> !grant.contains("WITH GRANT OPTION"));
    }
}
