package com.stockflow.platform.database;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Applies the real Flyway chain through V18, inserts legacy fixtures, then upgrades only stockflow_verify. */
class WarehouseV18UpgradeIT {
    private static final String RUNTIME_USER = "stockflow_verify_runtime";
    private static final String MIGRATION_USER = "stockflow_verify_migrator";

    @EnabledIfSystemProperty(named = "stockflow.test.scenario", matches = "v18-to-v19-upgrade")
    @Test
    void preservesV18WarehouseAndAssignmentIdentityThroughV19() throws Exception {
        try (var context = guardedContext()) {
            var environment = context.getEnvironment();
            String url = environment.getRequiredProperty("spring.flyway.url");
            String migrationUser = environment.getRequiredProperty("spring.flyway.user");
            String migrationPassword = environment.getRequiredProperty("spring.flyway.password");
            assertThat(migrationUser).isEqualTo(MIGRATION_USER);

            boolean emptySchema;
            try (Connection connection = DriverManager.getConnection(url, migrationUser, migrationPassword)) {
                assertThat(connection.getCatalog()).isEqualTo("stockflow_verify");
                assertSchemaOnlyGrants(connection,
                        List.of("SELECT", "INSERT", "UPDATE", "DELETE", "CREATE", "ALTER", "INDEX", "REFERENCES"));
                emptySchema = count(connection,
                        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()") == 0;
                if (!emptySchema) {
                    assertHistory(connection, 18);
                    assertV18WarehouseStructure(connection);
                }
            }

            if (emptySchema) migrateTo("18", url, migrationUser, migrationPassword);
            Fixture fixture;
            Map<String, Integer> v18Checksums;
            Map<String, List<List<String>>> before;
            try (Connection connection = DriverManager.getConnection(url, migrationUser, migrationPassword)) {
                v18Checksums = assertHistory(connection, 18);
                assertV18WarehouseStructure(connection);
                if (emptySchema) {
                    connection.setAutoCommit(false);
                    fixture = insertLegacyFixtures(connection);
                } else {
                    fixture = loadLegacyFixtures(connection);
                }
                before = snapshot(connection, fixture);
            }

            migrateTo("19", url, migrationUser, migrationPassword);
            try (Connection connection = DriverManager.getConnection(url, migrationUser, migrationPassword)) {
                Map<String, Integer> v19Checksums = assertHistory(connection, 19);
                assertThat(v19Checksums.entrySet()).filteredOn(entry -> !"19".equals(entry.getKey()))
                        .containsExactlyInAnyOrderElementsOf(v18Checksums.entrySet());
                assertV19WarehouseStructure(connection);
                assertThat(snapshot(connection, fixture)).isEqualTo(before);
                assertLegacyDraftState(connection, fixture);
                assertRoleReferences(connection, fixture);
                assertThat(count(connection, "SELECT COUNT(*) FROM warehouse_history")).isZero();
                assertThat(count(connection, "SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE()"))
                        .isZero();
            }
            System.out.println("Verified stockflow_verify: Flyway V1-V18 baseline, synthetic legacy rows, corrected V19, and identity preservation.");
        }
    }

    private static GenericApplicationContext guardedContext() {
        var context = new GenericApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                "explicitVerificationTarget", Map.of("stockflow.test.database", "stockflow_verify")));
        new TestDatabaseGuard().initialize(context);
        return context;
    }

    private static void migrateTo(String target, String url, String user, String password) {
        Flyway.configure()
                .dataSource(url, user, password)
                .locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion(target))
                .cleanDisabled(true)
                .load()
                .migrate();
    }

    private static Map<String, Integer> assertHistory(Connection connection, int expectedVersionCount) throws Exception {
        Map<String, Integer> checksums = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(
                        "SELECT version,checksum,success FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank")) {
            while (rows.next()) {
                String version = rows.getString("version");
                assertThat(rows.getBoolean("success")).as("Flyway V" + version + " success").isTrue();
                Object checksum = rows.getObject("checksum");
                checksums.put(version, checksum == null ? null : ((Number) checksum).intValue());
            }
        }
        assertThat(checksums).hasSize(expectedVersionCount);
        for (int version = 1; version <= expectedVersionCount; version++) {
            assertThat(checksums).containsKey(Integer.toString(version));
        }
        assertThat(count(connection, "SELECT COUNT(*) FROM flyway_schema_history WHERE success=0")).isZero();
        return checksums;
    }

    private static void assertV18WarehouseStructure(Connection connection) throws Exception {
        assertThat(columnNames(connection, "warehouses"))
                .containsExactlyInAnyOrder("id", "warehouse_code", "name", "created_at", "updated_at", "version");
        assertThat(columnType(connection, "warehouses", "warehouse_code")).isEqualTo("varchar(32)");
        assertThat(constraints(connection, "warehouses"))
                .contains("uq_warehouses_code", "ck_warehouses_code");
        assertThat(columnNames(connection, "employee_warehouse_assignments"))
                .contains("id", "employee_id", "warehouse_id", "assigned_at", "revoked_at", "version");
        assertThat(columnNames(connection, "employee_role_assignments"))
                .contains("id", "employee_id", "role_code", "warehouse_assignment_id", "warehouse_id", "revoked_at");
        assertThat(constraints(connection, "employee_role_assignments"))
                .contains("fk_era_employee_warehouse_scope", "ck_era_scope");
    }

    private static Fixture insertLegacyFixtures(Connection connection) throws Exception {
        UUID employeeA = UUID.randomUUID();
        UUID employeeB = UUID.randomUUID();
        List<WarehouseIdentity> warehouses = List.of(
                new WarehouseIdentity(UUID.randomUUID(), "WH-000001", "Legacy collision warehouse"),
                new WarehouseIdentity(UUID.randomUUID(), "LEGACY-000002", "Legacy north warehouse"),
                new WarehouseIdentity(UUID.randomUUID(), "LEGACY-000003", "Legacy south warehouse"));
        insertEmployee(connection, employeeA, "UPGRADE-EMP-A", "upgrade-a@migration.test");
        insertEmployee(connection, employeeB, "UPGRADE-EMP-B", "upgrade-b@migration.test");
        for (WarehouseIdentity warehouse : warehouses) insertWarehouse(connection, warehouse);

        Instant assigned = Instant.parse("2024-01-02T03:04:05.123456Z");
        Instant revoked = Instant.parse("2024-02-03T04:05:06.654321Z");
        List<AssignmentIdentity> assignments = List.of(
                new AssignmentIdentity(UUID.randomUUID(), employeeA, warehouses.get(0).id(), assigned, null),
                new AssignmentIdentity(UUID.randomUUID(), employeeA, warehouses.get(0).id(), assigned, revoked),
                new AssignmentIdentity(UUID.randomUUID(), employeeA, warehouses.get(1).id(), assigned, null),
                new AssignmentIdentity(UUID.randomUUID(), employeeB, warehouses.get(2).id(), assigned, null));
        for (AssignmentIdentity assignment : assignments) insertWarehouseAssignment(connection, assignment);

        List<RoleIdentity> roles = List.of(
                new RoleIdentity(UUID.randomUUID(), employeeA, "WAREHOUSE_STAFF", assignments.get(0), assigned, null),
                new RoleIdentity(UUID.randomUUID(), employeeA, "PROCUREMENT_MANAGER", assignments.get(1), assigned, revoked),
                new RoleIdentity(UUID.randomUUID(), employeeA, "AUDITOR", assignments.get(2), assigned, null),
                new RoleIdentity(UUID.randomUUID(), employeeB, "INVENTORY_MANAGER", assignments.get(3), assigned, null));
        for (RoleIdentity role : roles) insertRoleAssignment(connection, role);
        connection.commit();
        return new Fixture(employeeA, employeeB, warehouses, assignments, roles);
    }

    private static Fixture loadLegacyFixtures(Connection connection) throws Exception {
        Map<String, UUID> employeeIds = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(
                "SELECT employee_code,id FROM employees WHERE employee_code IN ('UPGRADE-EMP-A','UPGRADE-EMP-B') ORDER BY employee_code")) {
            while (rows.next()) employeeIds.put(rows.getString(1), uuid(rows.getBytes(2)));
        }
        assertThat(employeeIds.keySet()).containsExactly("UPGRADE-EMP-A", "UPGRADE-EMP-B");

        List<WarehouseIdentity> warehouses = new ArrayList<>();
        Map<UUID, WarehouseIdentity> warehouseById = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("""
                SELECT id,warehouse_code,name FROM warehouses
                WHERE warehouse_code IN ('WH-000001','LEGACY-000002','LEGACY-000003') ORDER BY warehouse_code
                """)) {
            while (rows.next()) {
                var warehouse = new WarehouseIdentity(uuid(rows.getBytes(1)), rows.getString(2), rows.getString(3));
                warehouses.add(warehouse);
                warehouseById.put(warehouse.id(), warehouse);
            }
        }
        assertThat(warehouses).hasSize(3);

        List<AssignmentIdentity> assignments = new ArrayList<>();
        Map<UUID, AssignmentIdentity> assignmentById = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("""
                SELECT a.id,a.employee_id,a.warehouse_id,a.assigned_at,a.revoked_at
                FROM employee_warehouse_assignments a JOIN employees e ON e.id=a.employee_id
                WHERE e.employee_code IN ('UPGRADE-EMP-A','UPGRADE-EMP-B') ORDER BY HEX(a.id)
                """)) {
            while (rows.next()) {
                Timestamp revokedAt = rows.getTimestamp(5);
                var assignment = new AssignmentIdentity(uuid(rows.getBytes(1)), uuid(rows.getBytes(2)),
                        uuid(rows.getBytes(3)), rows.getTimestamp(4).toInstant(), revokedAt == null ? null : revokedAt.toInstant());
                assignments.add(assignment);
                assignmentById.put(assignment.id(), assignment);
            }
        }
        assertThat(assignments).hasSize(4);

        List<RoleIdentity> roles = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("""
                SELECT r.id,r.employee_id,r.role_code,r.warehouse_assignment_id,r.assigned_at,r.revoked_at
                FROM employee_role_assignments r JOIN employees e ON e.id=r.employee_id
                WHERE e.employee_code IN ('UPGRADE-EMP-A','UPGRADE-EMP-B') ORDER BY HEX(r.id)
                """)) {
            while (rows.next()) {
                AssignmentIdentity assignment = assignmentById.get(uuid(rows.getBytes(4)));
                assertThat(assignment).as("role assignment's referenced warehouse assignment").isNotNull();
                Timestamp revokedAt = rows.getTimestamp(6);
                roles.add(new RoleIdentity(uuid(rows.getBytes(1)), uuid(rows.getBytes(2)), rows.getString(3),
                        assignment, rows.getTimestamp(5).toInstant(), revokedAt == null ? null : revokedAt.toInstant()));
            }
        }
        assertThat(roles).hasSize(4);
        assertThat(assignments).allMatch(assignment -> warehouseById.containsKey(assignment.warehouseId()));
        return new Fixture(employeeIds.get("UPGRADE-EMP-A"), employeeIds.get("UPGRADE-EMP-B"),
                List.copyOf(warehouses), List.copyOf(assignments), List.copyOf(roles));
    }

    private static void insertEmployee(Connection connection, UUID id, String code, String email) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')")) {
            statement.setBytes(1, bytes(id));
            statement.setString(2, code);
            statement.setString(3, email);
            statement.setString(4, code);
            statement.executeUpdate();
        }
    }

    private static void insertWarehouse(Connection connection, WarehouseIdentity warehouse) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)")) {
            statement.setBytes(1, bytes(warehouse.id()));
            statement.setString(2, warehouse.code());
            statement.setString(3, warehouse.name());
            statement.executeUpdate();
        }
    }

    private static void insertWarehouseAssignment(Connection connection, AssignmentIdentity assignment) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id,assigned_at,revoked_at,created_at,version)
                VALUES(?,?,?,?,?,?,0)
                """)) {
            statement.setBytes(1, bytes(assignment.id()));
            statement.setBytes(2, bytes(assignment.employeeId()));
            statement.setBytes(3, bytes(assignment.warehouseId()));
            statement.setTimestamp(4, Timestamp.from(assignment.assignedAt()));
            if (assignment.revokedAt() == null) statement.setNull(5, java.sql.Types.TIMESTAMP);
            else statement.setTimestamp(5, Timestamp.from(assignment.revokedAt()));
            statement.setTimestamp(6, Timestamp.from(assignment.assignedAt()));
            statement.executeUpdate();
        }
    }

    private static void insertRoleAssignment(Connection connection, RoleIdentity role) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id,assigned_at,revoked_at,created_at,version)
                VALUES(?,?,?,?,?,?,?,?,0)
                """)) {
            statement.setBytes(1, bytes(role.id()));
            statement.setBytes(2, bytes(role.employeeId()));
            statement.setString(3, role.roleCode());
            statement.setBytes(4, bytes(role.assignment().id()));
            statement.setBytes(5, bytes(role.assignment().warehouseId()));
            statement.setTimestamp(6, Timestamp.from(role.assignedAt()));
            if (role.revokedAt() == null) statement.setNull(7, java.sql.Types.TIMESTAMP);
            else statement.setTimestamp(7, Timestamp.from(role.revokedAt()));
            statement.setTimestamp(8, Timestamp.from(role.assignedAt()));
            statement.executeUpdate();
        }
    }

    private static Map<String, List<List<String>>> snapshot(Connection connection, Fixture fixture) throws Exception {
        Map<String, List<List<String>>> snapshot = new LinkedHashMap<>();
        snapshot.put("employees", snapshotRows(connection, """
                SELECT HEX(id),employee_code,email,first_name,COALESCE(last_name,'<NULL>'),lifecycle_status,
                       CAST(version AS CHAR)
                FROM employees WHERE id IN ({ids}) ORDER BY HEX(id)
                """, List.of(fixture.employeeA(), fixture.employeeB())));
        snapshot.put("warehouses", snapshotRows(connection, """
                SELECT HEX(id),warehouse_code,name,DATE_FORMAT(created_at,'%Y-%m-%d %H:%i:%s.%f'),
                       DATE_FORMAT(updated_at,'%Y-%m-%d %H:%i:%s.%f'),CAST(version AS CHAR)
                FROM warehouses WHERE id IN ({ids}) ORDER BY HEX(id)
                """, fixture.warehouses().stream().map(WarehouseIdentity::id).toList()));
        snapshot.put("employee_warehouse_assignments", snapshotRows(connection, """
                SELECT HEX(id),HEX(employee_id),HEX(warehouse_id),DATE_FORMAT(assigned_at,'%Y-%m-%d %H:%i:%s.%f'),
                       COALESCE(DATE_FORMAT(revoked_at,'%Y-%m-%d %H:%i:%s.%f'),'<NULL>'),
                       COALESCE(HEX(assigned_by),'<NULL>'),COALESCE(HEX(revoked_by),'<NULL>'),
                       DATE_FORMAT(created_at,'%Y-%m-%d %H:%i:%s.%f'),CAST(version AS CHAR)
                FROM employee_warehouse_assignments WHERE id IN ({ids}) ORDER BY HEX(id)
                """, fixture.assignments().stream().map(AssignmentIdentity::id).toList()));
        snapshot.put("employee_role_assignments", snapshotRows(connection, """
                SELECT HEX(id),HEX(employee_id),role_code,HEX(warehouse_assignment_id),HEX(warehouse_id),
                       DATE_FORMAT(assigned_at,'%Y-%m-%d %H:%i:%s.%f'),
                       COALESCE(DATE_FORMAT(revoked_at,'%Y-%m-%d %H:%i:%s.%f'),'<NULL>'),
                       COALESCE(HEX(assigned_by),'<NULL>'),COALESCE(HEX(revoked_by),'<NULL>'),
                       DATE_FORMAT(created_at,'%Y-%m-%d %H:%i:%s.%f'),CAST(version AS CHAR)
                FROM employee_role_assignments WHERE id IN ({ids}) ORDER BY HEX(id)
                """, fixture.roles().stream().map(RoleIdentity::id).toList()));
        return snapshot;
    }

    private static List<List<String>> snapshotRows(Connection connection, String queryTemplate, List<UUID> ids) throws Exception {
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        try (PreparedStatement statement = connection.prepareStatement(queryTemplate.replace("{ids}", placeholders))) {
            for (int index = 0; index < ids.size(); index++) statement.setBytes(index + 1, bytes(ids.get(index)));
            try (ResultSet rows = statement.executeQuery()) {
                List<List<String>> snapshot = new ArrayList<>();
                int columns = rows.getMetaData().getColumnCount();
                while (rows.next()) {
                    List<String> row = new ArrayList<>(columns);
                    for (int column = 1; column <= columns; column++) row.add(rows.getString(column));
                    snapshot.add(row);
                }
                return snapshot;
            }
        }
    }

    private static void assertLegacyDraftState(Connection connection, Fixture fixture) throws Exception {
        for (WarehouseIdentity warehouse : fixture.warehouses()) {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT lifecycle_status,ever_activated,address_line_1,address_line_2,city,state,postal_code
                    FROM warehouses WHERE id=?
                    """)) {
                statement.setBytes(1, bytes(warehouse.id()));
                try (ResultSet row = statement.executeQuery()) {
                    assertThat(row.next()).isTrue();
                    assertThat(row.getString(1)).isEqualTo("DRAFT");
                    assertThat(row.getBoolean(2)).isFalse();
                    for (int column = 3; column <= 7; column++) assertThat(row.getString(column)).isNull();
                }
            }
        }
    }

    private static void assertRoleReferences(Connection connection, Fixture fixture) throws Exception {
        for (RoleIdentity role : fixture.roles()) {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT r.employee_id,r.warehouse_assignment_id,r.warehouse_id,a.employee_id,a.warehouse_id
                    FROM employee_role_assignments r
                    JOIN employee_warehouse_assignments a ON a.id=r.warehouse_assignment_id
                    WHERE r.id=?
                    """)) {
                statement.setBytes(1, bytes(role.id()));
                try (ResultSet row = statement.executeQuery()) {
                    assertThat(row.next()).isTrue();
                    assertThat(row.getBytes(1)).containsExactly(bytes(role.employeeId()));
                    assertThat(row.getBytes(2)).containsExactly(bytes(role.assignment().id()));
                    assertThat(row.getBytes(3)).containsExactly(bytes(role.assignment().warehouseId()));
                    assertThat(row.getBytes(4)).containsExactly(bytes(role.employeeId()));
                    assertThat(row.getBytes(5)).containsExactly(bytes(role.assignment().warehouseId()));
                }
            }
        }
    }

    private static void assertV19WarehouseStructure(Connection connection) throws Exception {
        assertThat(columnNames(connection, "warehouses")).containsExactlyInAnyOrder(
                "id", "warehouse_code", "name", "created_at", "updated_at", "version", "warehouse_type",
                "description", "address_line_1", "address_line_2", "city", "state", "postal_code", "country_code",
                "time_zone", "contact_name", "contact_email", "contact_phone", "operating_hours", "lifecycle_status",
                "ever_activated", "closing_from_status", "suspension_category", "safety_restriction",
                "allow_new_procurement", "allow_new_sales_orders", "allow_incoming_transfers", "allow_outgoing_transfers",
                "primary_manager_employee_id");
        assertThat(columnType(connection, "warehouses", "warehouse_code")).isEqualTo("varchar(50)");
        assertThat(constraints(connection, "warehouses")).contains(
                "uq_warehouses_code", "ck_warehouses_code", "fk_warehouses_primary_manager", "ck_warehouses_type",
                "ck_warehouses_country", "ck_warehouses_lifecycle", "ck_warehouses_ever_activated",
                "ck_warehouses_closing_from", "ck_warehouses_safety", "ck_warehouses_suspension");
        assertThat(indexNames(connection, "warehouses")).contains(
                "ix_warehouses_lifecycle_type", "ix_warehouses_location", "ix_warehouses_primary_manager");
        assertThat(tableNames(connection)).contains(
                "warehouse_code_allocator", "warehouse_organization_lock", "warehouse_history");
        assertThat(constraints(connection, "warehouse_history"))
                .contains("fk_warehouse_history_warehouse", "fk_warehouse_history_actor");
        assertThat(indexNames(connection, "warehouse_history")).contains("ix_warehouse_history_resource");
        assertThat(constraints(connection, "warehouse_code_allocator")).contains("ck_warehouse_allocator_value");
    }

    private static List<String> columnNames(Connection connection, String table) throws Exception {
        return queryStrings(connection,
                "SELECT column_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='" + table + "' ORDER BY ordinal_position");
    }

    private static String columnType(Connection connection, String table, String column) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT column_type FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=? AND column_name=?")) {
            statement.setString(1, table);
            statement.setString(2, column);
            try (ResultSet row = statement.executeQuery()) {
                assertThat(row.next()).isTrue();
                return row.getString(1).toLowerCase(Locale.ROOT);
            }
        }
    }

    private static List<String> constraints(Connection connection, String table) throws Exception {
        return queryStrings(connection, "SELECT constraint_name FROM information_schema.table_constraints WHERE table_schema=DATABASE() AND table_name='"
                + table + "'");
    }

    private static List<String> indexNames(Connection connection, String table) throws Exception {
        return queryStrings(connection, "SELECT DISTINCT index_name FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='"
                + table + "'");
    }

    private static List<String> tableNames(Connection connection) throws Exception {
        return queryStrings(connection,
                "SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE()");
    }

    private static List<String> queryStrings(Connection connection, String query) throws Exception {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(query)) {
            List<String> values = new ArrayList<>();
            while (rows.next()) values.add(rows.getString(1));
            return values;
        }
    }

    private static long count(Connection connection, String query) throws Exception {
        try (Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery(query)) {
            assertThat(row.next()).isTrue();
            return row.getLong(1);
        }
    }

    private static void assertSchemaOnlyGrants(Connection connection, List<String> expectedPrivileges) throws Exception {
        List<String> grants = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("SHOW GRANTS FOR CURRENT_USER()")) {
            while (rows.next()) grants.add(rows.getString(1).toUpperCase(Locale.ROOT));
        }
        assertThat(grants).hasSize(2);
        assertThat(grants).anyMatch(grant -> grant.contains("USAGE ON *.*"));
        String schemaGrant = grants.stream().filter(grant -> grant.contains("ON `STOCKFLOW_VERIFY`.*"))
                .findFirst().orElseThrow(() -> new AssertionError("Expected schema-scoped verification grant."));
        String privilegeList = schemaGrant.substring("GRANT ".length(), schemaGrant.indexOf(" ON `STOCKFLOW_VERIFY`.*"));
        assertThat(List.of(privilegeList.split(", ")))
                .containsExactlyInAnyOrderElementsOf(expectedPrivileges.stream().map(p -> p.toUpperCase(Locale.ROOT)).toList());
        assertThat(grants).allMatch(grant -> !grant.contains("WITH GRANT OPTION"));
        assertThat(grants).allMatch(grant -> grant.contains("USAGE ON *.*") || grant.contains("ON `STOCKFLOW_VERIFY`.*"));
    }

    private static byte[] bytes(UUID id) {
        return java.nio.ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    private static UUID uuid(byte[] value) {
        var buffer = java.nio.ByteBuffer.wrap(value);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    private record WarehouseIdentity(UUID id, String code, String name) { }
    private record AssignmentIdentity(UUID id, UUID employeeId, UUID warehouseId, Instant assignedAt, Instant revokedAt) { }
    private record RoleIdentity(UUID id, UUID employeeId, String roleCode, AssignmentIdentity assignment,
            Instant assignedAt, Instant revokedAt) { }
    private record Fixture(UUID employeeA, UUID employeeB, List<WarehouseIdentity> warehouses,
            List<AssignmentIdentity> assignments, List<RoleIdentity> roles) { }
}
