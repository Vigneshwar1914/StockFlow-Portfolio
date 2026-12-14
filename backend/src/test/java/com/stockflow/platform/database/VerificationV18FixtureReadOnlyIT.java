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

/** Read-only inspection of the synthetic fixtures after the V18 snapshot query stopped the harness. */
class VerificationV18FixtureReadOnlyIT {
    @EnabledIfSystemProperty(named = "stockflow.test.scenario", matches = "v18-fixture-inspection")
    @Test
    void verifiesV18FixtureCountsCodesAndReferencesWithoutChangingThem() throws Exception {
        try (var context = new GenericApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                    "explicitVerificationTarget", Map.of("stockflow.test.database", "stockflow_verify")));
            new TestDatabaseGuard().initialize(context);
            var environment = context.getEnvironment();
            try (var connection = DriverManager.getConnection(
                    environment.getRequiredProperty("spring.datasource.url"),
                    environment.getRequiredProperty("spring.datasource.username"),
                    environment.getRequiredProperty("spring.datasource.password"))) {
                connection.setReadOnly(true);
                List<String> versions = new ArrayList<>();
                try (Statement statement = connection.createStatement();
                        ResultSet rows = statement.executeQuery(
                                "SELECT version,success FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank")) {
                    while (rows.next()) {
                        versions.add(rows.getString(1));
                        assertThat(rows.getBoolean(2)).isTrue();
                    }
                }
                assertThat(versions).containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1, 18)
                        .mapToObj(Integer::toString).toList());
                assertThat(count(connection, "SELECT COUNT(*) FROM employees WHERE employee_code LIKE 'UPGRADE-EMP-%'")).isEqualTo(2);
                assertThat(count(connection, "SELECT COUNT(*) FROM warehouses WHERE warehouse_code IN ('WH-000001','LEGACY-000002','LEGACY-000003')")).isEqualTo(3);
                assertThat(count(connection, """
                        SELECT COUNT(*) FROM employee_warehouse_assignments a
                        JOIN employees e ON e.id=a.employee_id WHERE e.employee_code LIKE 'UPGRADE-EMP-%'
                        """)).isEqualTo(4);
                assertThat(count(connection, """
                        SELECT COUNT(*) FROM employee_role_assignments r
                        JOIN employees e ON e.id=r.employee_id WHERE e.employee_code LIKE 'UPGRADE-EMP-%'
                        """)).isEqualTo(4);
                assertThat(count(connection, """
                        SELECT COUNT(*) FROM employee_role_assignments r
                        JOIN employees e ON e.id=r.employee_id
                        LEFT JOIN employee_warehouse_assignments a
                          ON a.id=r.warehouse_assignment_id AND a.employee_id=r.employee_id AND a.warehouse_id=r.warehouse_id
                        WHERE e.employee_code LIKE 'UPGRADE-EMP-%' AND a.id IS NULL
                        """)).isZero();
                System.out.println("Read-only inspection confirms the V18 synthetic fixture set: 2 employees, 3 warehouses, 4 warehouse assignments, and 4 scoped-role assignments.");
            }
        }
    }

    private static long count(java.sql.Connection connection, String sql) throws Exception {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            assertThat(rows.next()).isTrue();
            return rows.getLong(1);
        }
    }
}
