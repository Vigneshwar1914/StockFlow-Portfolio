package com.stockflow.platform.database;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class DatabaseFoundationIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired Environment environment;

    @Test void flywayAppliesTheCurrentSchemaAndHibernateValidatesIt() {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success = 1", Integer.class)).isEqualTo(26);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'schema_metadata'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'employee_credentials'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name IN ('account_action_tokens','administrator_bootstrap','employee_email_change_requests')", Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name IN ('authentication_sessions', 'refresh_tokens', 'employee_login_throttles', 'login_ip_windows')", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'security_audit_events'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name IN ('products','product_sku_allocation')", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name IN ('product_price_history','product_unit_conversions','product_configuration_history')", Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('global_capabilities','global_role_capabilities','employee_global_grants','global_grant_audit')", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('suppliers','supplier_contacts','supplier_addresses','supplier_approval_history','supplier_amendments','supplier_amendment_history','supplier_catalogue_guard')", Integer.class)).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('product_warehouse_mappings','inventory_balances')", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('inventory_source_documents','stock_movements')", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='inventory_balances' AND column_name IN ('sellable_quantity','damaged_quantity','quarantined_quantity','physical_quantity','next_posting_sequence','valuation_status','carrying_value')", Integer.class)).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='stock_movements' AND column_name IN ('sequence_number','idempotency_key','source_document_id','actor_employee_id','authorization_context','occurred_at','correlation_id','reversal_of_movement_id','sellable_before','sellable_delta','sellable_after','damaged_before','damaged_delta','damaged_after','quarantined_before','quarantined_delta','quarantined_after','carrying_value_delta')", Integer.class)).isEqualTo(18);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND event_object_table IN ('inventory_balances','stock_movements')", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='opening_stock_entries'", Integer.class)).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('purchase_orders','purchase_order_lines','goods_receipts','goods_receipt_lines')", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('warehouse_transfers','warehouse_transfer_lines','warehouse_transfer_reservations','warehouse_transfer_dispatches','warehouse_transfer_dispatch_lines','warehouse_transfer_receipts','warehouse_transfer_receipt_lines','stock_adjustments')", Integer.class)).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('organization_settings','employee_profile_preferences')", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='products' AND ((column_name IN ('purchase_reference_cost','standard_selling_price') AND column_type='decimal(19,6)') OR (column_name='gst_rate' AND column_type='decimal(7,4)'))", Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='products' AND column_name='canonical_gtin' AND extra LIKE '%STORED GENERATED%'", Integer.class)).isEqualTo(1);
        String expectedDatabase = environment.getProperty("stockflow.test.database", "stockflow_test");
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo(expectedDatabase);
        assertThat(jdbc.queryForObject("SELECT @@port", Integer.class)).isEqualTo(3306);
        assertThat(jdbc.queryForObject("SELECT VERSION() LIKE '8.4.%'", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT @@SESSION.time_zone", String.class)).isEqualTo("+00:00");
        assertThat(jdbc.queryForObject("SELECT @@SESSION.sql_mode", String.class)).contains("STRICT_TRANS_TABLES");
        assertThat(jdbc.queryForObject("SELECT @@character_set_database", String.class)).isEqualTo("utf8mb4");
        assertThat(jdbc.queryForObject("SELECT @@collation_database", String.class)).isEqualTo("utf8mb4_0900_ai_ci");
        assertThat(jdbc.queryForObject("SELECT engine FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'schema_metadata'", String.class))
                .isEqualTo("InnoDB");
    }

    @Test void testAndMigrationAccountsHaveOnlyTheirExpectedTestSchemaGrants() throws SQLException {
        List<String> testGrants = jdbc.query("SHOW GRANTS", (row, rowNumber) -> row.getString(1));
        String expectedDatabase = environment.getProperty("stockflow.test.database", "stockflow_test");
        if ("stockflow_verify".equals(expectedDatabase)) {
            assertVerificationGrantSet(testGrants, "stockflow_verify_runtime", "stockflow_verify",
                    List.of("SELECT", "INSERT", "UPDATE", "DELETE"));
            String migrationUrl = environment.getRequiredProperty("spring.flyway.url");
            String migrationUser = environment.getRequiredProperty("spring.flyway.user");
            String migrationPassword = environment.getRequiredProperty("spring.flyway.password");
            assertThat(migrationUrl).isEqualTo(environment.getRequiredProperty("spring.datasource.url"));
            assertThat(migrationUser).isEqualTo("stockflow_verify_migrator");
            try (var migrationConnection = DriverManager.getConnection(migrationUrl, migrationUser, migrationPassword);
                 var statement = migrationConnection.createStatement();
                 var results = statement.executeQuery("SHOW GRANTS FOR CURRENT_USER()")) {
                var migrationGrants = new java.util.ArrayList<String>();
                while (results.next()) migrationGrants.add(results.getString(1));
                assertVerificationGrantSet(migrationGrants, migrationUser, "stockflow_verify",
                        List.of("SELECT", "INSERT", "UPDATE", "DELETE", "CREATE", "ALTER", "INDEX", "REFERENCES"));
            }
            return;
        }

        assertThat(testGrants).hasSize(2);
        assertThat(testGrants).anySatisfy(grant -> {
            assertThat(grant).contains("SELECT", "INSERT", "UPDATE", "DELETE", "stockflow_test");
            assertThat(grant).doesNotContain("CREATE", "ALTER", "DROP", "INDEX", "REFERENCES");
        });

        String testUrl = environment.getRequiredProperty("spring.datasource.url");
        String migrationUser = environment.getRequiredProperty("spring.flyway.user");
        String migrationPassword = environment.getRequiredProperty("spring.flyway.password");
        try (var migrationConnection = DriverManager.getConnection(testUrl, migrationUser, migrationPassword);
             var statement = migrationConnection.createStatement();
             var results = statement.executeQuery("SHOW GRANTS")) {
            var migrationGrants = new java.util.ArrayList<String>();
            while (results.next()) migrationGrants.add(results.getString(1));
            assertThat(migrationGrants).hasSize(3);
            assertThat(migrationGrants).anySatisfy(grant -> {
                assertThat(grant).contains("SELECT", "INSERT", "UPDATE", "DELETE", "CREATE", "ALTER", "DROP", "INDEX", "REFERENCES", "stockflow_test");
            });
            assertThat(migrationGrants).anySatisfy(grant -> assertThat(grant).contains("stockflow_local"));
        }
    }

    private static void assertVerificationGrantSet(List<String> grants, String account, String schema,
            List<String> expectedPrivileges) {
        assertThat(grants).hasSize(2);
        String target = "`" + account + "`@`127.0.0.1`";
        String globalUsage = grants.stream().filter(grant -> grant.toUpperCase(java.util.Locale.ROOT)
                .startsWith("GRANT USAGE ON *.* TO " + target.toUpperCase(java.util.Locale.ROOT)))
                .findFirst().orElseThrow(() -> new AssertionError("Expected only global USAGE for " + account));
        String schemaGrant = grants.stream().filter(grant -> grant.toUpperCase(java.util.Locale.ROOT)
                .contains("ON `" + schema.toUpperCase(java.util.Locale.ROOT) + "`.* TO " + target.toUpperCase(java.util.Locale.ROOT)))
                .findFirst().orElseThrow(() -> new AssertionError("Expected schema-only grant for " + schema));
        assertThat(grants).contains(globalUsage, schemaGrant);
        assertThat(grants).allMatch(grant -> !grant.toUpperCase(java.util.Locale.ROOT).contains("WITH GRANT OPTION"));
        String upperGrant = schemaGrant.toUpperCase(java.util.Locale.ROOT);
        String prefix = "GRANT ";
        String suffix = " ON `" + schema.toUpperCase(java.util.Locale.ROOT) + "`.* TO " + target.toUpperCase(java.util.Locale.ROOT);
        String privilegeList = upperGrant.substring(prefix.length(), upperGrant.indexOf(suffix));
        assertThat(List.of(privilegeList.split(",\\s*")))
                .containsExactlyInAnyOrderElementsOf(expectedPrivileges.stream()
                        .map(privilege -> privilege.toUpperCase(java.util.Locale.ROOT)).toList());
    }
}
