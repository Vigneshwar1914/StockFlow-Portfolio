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

/** Read-only final evidence summary for the completed V18-to-V19 verification. */
class VerificationV19EvidenceIT {
    @EnabledIfSystemProperty(named = "stockflow.test.scenario", matches = "v19-upgrade-evidence")
    @Test
    void reportsMigratedHistoryAndPreservedLegacyIdentities() throws Exception {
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
                List<String> history = new ArrayList<>();
                int failed = 0;
                try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(
                        "SELECT version,success FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank")) {
                    while (rows.next()) {
                        history.add(rows.getString(1));
                        if (!rows.getBoolean(2)) failed++;
                    }
                }
                assertThat(history).containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1, 19)
                        .mapToObj(Integer::toString).toList());
                assertThat(failed).isZero();

                List<String> warehouseEvidence = new ArrayList<>();
                try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("""
                        SELECT warehouse_code,HEX(id),name,lifecycle_status,ever_activated,
                               address_line_1,city,state,postal_code,CAST(version AS CHAR)
                        FROM warehouses WHERE warehouse_code IN ('WH-000001','LEGACY-000002','LEGACY-000003')
                        ORDER BY warehouse_code
                        """)) {
                    while (rows.next()) {
                        assertThat(rows.getString(4)).isEqualTo("DRAFT");
                        assertThat(rows.getBoolean(5)).isFalse();
                        for (int column = 6; column <= 9; column++) assertThat(rows.getString(column)).isNull();
                        warehouseEvidence.add(rows.getString(1) + "=" + rows.getString(2)
                                + " name=" + rows.getString(3) + " version=" + rows.getString(10));
                    }
                }
                assertThat(warehouseEvidence).hasSize(3);
                List<String> assignmentEvidence = queryStrings(connection, """
                        SELECT HEX(a.id),e.employee_code,w.warehouse_code,
                               DATE_FORMAT(a.assigned_at,'%Y-%m-%dT%H:%i:%s.%f'),
                               COALESCE(DATE_FORMAT(a.revoked_at,'%Y-%m-%dT%H:%i:%s.%f'),'<NULL>'),CAST(a.version AS CHAR)
                        FROM employee_warehouse_assignments a
                        JOIN employees e ON e.id=a.employee_id JOIN warehouses w ON w.id=a.warehouse_id
                        WHERE e.employee_code LIKE 'UPGRADE-EMP-%' ORDER BY HEX(a.id)
                        """);
                List<String> roleEvidence = queryStrings(connection, """
                        SELECT HEX(r.id),e.employee_code,r.role_code,HEX(r.warehouse_assignment_id),
                               w.warehouse_code,COALESCE(DATE_FORMAT(r.revoked_at,'%Y-%m-%dT%H:%i:%s.%f'),'<NULL>'),CAST(r.version AS CHAR)
                        FROM employee_role_assignments r
                        JOIN employees e ON e.id=r.employee_id
                        JOIN employee_warehouse_assignments a ON a.id=r.warehouse_assignment_id
                        JOIN warehouses w ON w.id=a.warehouse_id
                        WHERE e.employee_code LIKE 'UPGRADE-EMP-%' ORDER BY HEX(r.id)
                        """);
                assertThat(assignmentEvidence).hasSize(4);
                assertThat(roleEvidence).hasSize(4);
                assertThat(count(connection, "SELECT COUNT(*) FROM warehouse_history")).isZero();
                assertThat(count(connection, "SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE()")).isZero();
                long abandonedConcurrencyCategories = count(connection,
                        "SELECT COUNT(*) FROM categories WHERE name LIKE 'Offer race category %'");
                long abandonedConcurrencyProducts = count(connection,
                        "SELECT COUNT(*) FROM products WHERE product_name='Offer race product'");
                System.out.println("V19 evidence: successful history V1-V19; failed migrations=0; preserved warehouses=" + warehouseEvidence);
                System.out.println("V19 evidence: employee warehouse assignment identities=" + assignmentEvidence);
                System.out.println("V19 evidence: warehouse-scoped role assignment identities=" + roleEvidence);
                System.out.println("V19 evidence: employee warehouse assignments=4; scoped-role assignments=4; warehouse history=0; triggers=0.");
                System.out.println("V19 evidence: abandoned rows from earlier failed concurrency-test cleanup: categories="
                        + abandonedConcurrencyCategories + ", products=" + abandonedConcurrencyProducts + ".");
            }
        }
    }

    private static long count(java.sql.Connection connection, String sql) throws Exception {
        try (Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery(sql)) {
            assertThat(row.next()).isTrue();
            return row.getLong(1);
        }
    }

    private static List<String> queryStrings(java.sql.Connection connection, String sql) throws Exception {
        List<String> values = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                List<String> columns = new ArrayList<>();
                for (int index = 1; index <= rows.getMetaData().getColumnCount(); index++) columns.add(rows.getString(index));
                values.add(String.join("|", columns));
            }
        }
        return values;
    }
}
