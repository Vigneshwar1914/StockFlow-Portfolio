package com.stockflow.platform.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Read-only inspection of the V18 state after the first migration harness stopped on its checksum assumption. */
class VerificationV18ReadOnlyInspectionIT {
    @EnabledIfSystemProperty(named = "stockflow.test.scenario", matches = "v18-schema-inspection")
    @Test
    void inspectsFlywayV18HistoryAndWarehouseSchemaWithoutChangingIt() throws Exception {
        try (var context = new GenericApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                    "explicitVerificationTarget", Map.of("stockflow.test.database", "stockflow_verify")));
            new TestDatabaseGuard().initialize(context);
            var environment = context.getEnvironment();
            try (var connection = DriverManager.getConnection(
                    environment.getRequiredProperty("spring.flyway.url"),
                    environment.getRequiredProperty("spring.flyway.user"),
                    environment.getRequiredProperty("spring.flyway.password"))) {
                connection.setReadOnly(true);
                List<String> history = new ArrayList<>();
                List<String> nullChecksums = new ArrayList<>();
                try (Statement statement = connection.createStatement();
                        ResultSet rows = statement.executeQuery(
                                "SELECT version,success,checksum FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank")) {
                    while (rows.next()) {
                        String version = rows.getString(1);
                        assertThat(rows.getBoolean(2)).as("Flyway V" + version + " success").isTrue();
                        history.add(version);
                        rows.getObject(3);
                        if (rows.wasNull()) nullChecksums.add(version);
                    }
                }
                assertThat(history).containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1, 18)
                        .mapToObj(Integer::toString).toList());
                assertThat(nullChecksums).containsExactly("16");
                assertThat(columnNames(connection)).containsExactlyInAnyOrder(
                        "id", "warehouse_code", "name", "created_at", "updated_at", "version");
                assertThat(count(connection, "SELECT COUNT(*) FROM employees")).isZero();
                assertThat(count(connection, "SELECT COUNT(*) FROM warehouses")).isZero();
                assertThat(count(connection, "SELECT COUNT(*) FROM employee_warehouse_assignments")).isZero();
                assertThat(count(connection, "SELECT COUNT(*) FROM employee_role_assignments")).isZero();
                System.out.println("Read-only inspection confirms stockflow_verify at successful V18 with V16's nullable Java-migration checksum and no business fixtures.");
            }
        }
    }

    private static List<String> columnNames(java.sql.Connection connection) throws Exception {
        List<String> columns = new ArrayList<>();
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(
                        "SELECT column_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='warehouses' ORDER BY ordinal_position")) {
            while (rows.next()) columns.add(rows.getString(1));
        }
        return columns;
    }

    private static long count(java.sql.Connection connection, String sql) throws Exception {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            assertThat(rows.next()).isTrue();
            return rows.getLong(1);
        }
    }
}
