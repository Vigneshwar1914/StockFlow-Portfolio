package com.stockflow.platform.employee;

import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import java.util.Map;
import java.util.stream.Collectors;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class EmployeeAccessFoundationIT {
    @Autowired JdbcTemplate jdbc;

    @Test
    void onlyTheSixApprovedRolesAreSeededWithTheirAccessScopes() {
        Map<String, String> roleScopes = jdbc.query("SELECT role_code, scope_type FROM roles",
                (row, rowNumber) -> Map.entry(row.getString("role_code"), row.getString("scope_type")))
                .stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

        assertThat(roleScopes).containsExactlyInAnyOrderEntriesOf(Map.of(
                "SUPER_ADMIN", "ORGANIZATION",
                "INVENTORY_MANAGER", "WAREHOUSE",
                "PROCUREMENT_MANAGER", "WAREHOUSE",
                "WAREHOUSE_STAFF", "WAREHOUSE",
                "SALES_MANAGER", "WAREHOUSE",
                "AUDITOR", "WAREHOUSE"));
    }

    @Test
    @Transactional
    void employeeCodeAndEmailMustBeCanonicalAndUniqueEvenForDeactivatedEmployees() {
        String code = "SF-IT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String email = "it-" + UUID.randomUUID() + "@stockflow.test";
        insertEmployee(uuid(), code, email, "DEACTIVATED");
        assertSqlConstraintViolation(() -> insertEmployee(uuid(), code, "other-" + UUID.randomUUID() + "@stockflow.test", "ACTIVE"));
        assertThatThrownBy(() -> insertEmployee(uuid(), "SF-IT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(), email, "ACTIVE"))
                .hasRootCauseInstanceOf(java.sql.SQLException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO employees (id, employee_code, email, first_name, lifecycle_status) VALUES (?, ?, ?, ?, ?)",
                uuid(), "sf-noncanonical", "a-" + UUID.randomUUID() + "@stockflow.test", "A", "ACTIVE"))
                .hasRootCauseInstanceOf(java.sql.SQLException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO employees (id, employee_code, email, first_name, lifecycle_status) VALUES (?, ?, ?, ?, ?)",
                uuid(), "SF-IT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(), "not-an-email", "A", "ACTIVE"))
                .hasRootCauseInstanceOf(java.sql.SQLException.class);
    }

    @Test
    @Transactional
    void warehouseRoleAssignmentsRequireMatchingEmployeeWarehouseAndKnownRole() {
        byte[] employee = uuid();
        byte[] otherEmployee = uuid();
        byte[] warehouse = uuid();
        byte[] assignment = uuid();
        insertEmployee(employee, "SF-IT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                "it-" + UUID.randomUUID() + "@stockflow.test", "ACTIVE");
        insertEmployee(otherEmployee, "SF-IT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                "it-" + UUID.randomUUID() + "@stockflow.test", "ACTIVE");
        jdbc.update("INSERT INTO warehouses (id, warehouse_code, name) VALUES (?, ?, ?)", warehouse,
                "WH-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(), "Integration warehouse");
        jdbc.update("INSERT INTO employee_warehouse_assignments (id, employee_id, warehouse_id) VALUES (?, ?, ?)", assignment, employee, warehouse);

        insertWarehouseRole(employee, "INVENTORY_MANAGER", assignment);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO employee_role_assignments (id, employee_id, role_code, warehouse_assignment_id, warehouse_id) VALUES (?, ?, ?, ?, ?)",
                uuid(), employee, "SALES_MANAGER", uuid(), warehouse))
                .hasRootCauseInstanceOf(java.sql.SQLException.class);
        assertSqlConstraintViolation(() -> jdbc.update("INSERT INTO employee_role_assignments (id, employee_id, role_code, warehouse_assignment_id, warehouse_id) VALUES (?, ?, ?, ?, ?)",
                uuid(), otherEmployee, "INVENTORY_MANAGER", assignment, warehouse));
        assertThatThrownBy(() -> jdbc.update("INSERT INTO employee_role_assignments (id, employee_id, role_code, warehouse_assignment_id, warehouse_id) VALUES (?, ?, ?, ?, ?)",
                uuid(), employee, "UNKNOWN_ROLE", assignment, warehouse))
                .hasRootCauseInstanceOf(java.sql.SQLException.class);
    }

    @Test
    @Transactional
    void duplicateActiveAssignmentsAreRejectedButRevokedHistoryCanBeReassigned() {
        byte[] employee = uuid();
        byte[] warehouse = uuid();
        byte[] assignment = uuid();
        insertEmployee(employee, "SF-IT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                "it-" + UUID.randomUUID() + "@stockflow.test", "ACTIVE");
        jdbc.update("INSERT INTO warehouses (id, warehouse_code, name) VALUES (?, ?, ?)", warehouse,
                "WH-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(), "Integration warehouse");
        jdbc.update("INSERT INTO employee_warehouse_assignments (id, employee_id, warehouse_id) VALUES (?, ?, ?)", assignment, employee, warehouse);
        assertSqlConstraintViolation(() -> jdbc.update("INSERT INTO employee_warehouse_assignments (id, employee_id, warehouse_id) VALUES (?, ?, ?)", uuid(), employee, warehouse));
        jdbc.update("UPDATE employee_warehouse_assignments SET revoked_at = UTC_TIMESTAMP(6) WHERE id = ?", assignment);
        jdbc.update("INSERT INTO employee_warehouse_assignments (id, employee_id, warehouse_id) VALUES (?, ?, ?)", uuid(), employee, warehouse);
    }

    @Test
    @Transactional
    void accountLifecycleAndRoleScopeAreConstrained() {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO employees (id, employee_code, email, first_name, lifecycle_status) VALUES (?, ?, ?, ?, ?)",
                uuid(), "SF-IT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                "it-" + UUID.randomUUID() + "@stockflow.test", "A", "SUSPENDED"))
                .hasRootCauseInstanceOf(java.sql.SQLException.class);
        byte[] employee = uuid();
        insertEmployee(employee, "SF-IT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                "it-" + UUID.randomUUID() + "@stockflow.test", "ACTIVE");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO employee_role_assignments (id, employee_id, role_code) VALUES (?, ?, ?)",
                uuid(), employee, "INVENTORY_MANAGER"))
                .hasRootCauseInstanceOf(java.sql.SQLException.class);
        byte[] superAdminAssignment = uuid();
        jdbc.update("INSERT INTO employee_role_assignments (id, employee_id, role_code) VALUES (?, ?, ?)", superAdminAssignment, employee, "SUPER_ADMIN");
        assertSqlConstraintViolation(() -> jdbc.update("INSERT INTO employee_role_assignments (id, employee_id, role_code) VALUES (?, ?, ?)", uuid(), employee, "SUPER_ADMIN"));
        jdbc.update("UPDATE employee_role_assignments SET revoked_at = UTC_TIMESTAMP(6) WHERE id = ?", superAdminAssignment);
        jdbc.update("INSERT INTO employee_role_assignments (id, employee_id, role_code) VALUES (?, ?, ?)", uuid(), employee, "SUPER_ADMIN");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_role_assignments WHERE employee_id = ? AND role_code = 'SUPER_ADMIN'", Integer.class, employee)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_role_assignments WHERE employee_id = ? AND role_code = 'SUPER_ADMIN' AND revoked_at IS NULL", Integer.class, employee)).isEqualTo(1);
        byte[] warehouse = uuid();
        jdbc.update("INSERT INTO warehouses (id, warehouse_code, name) VALUES (?, ?, ?)", warehouse,
                "WH-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(), "Integration warehouse");
        byte[] warehouseAssignment = uuid();
        jdbc.update("INSERT INTO employee_warehouse_assignments (id, employee_id, warehouse_id) VALUES (?, ?, ?)", warehouseAssignment, employee, warehouse);
        assertSqlConstraintViolation(() -> jdbc.update("INSERT INTO employee_role_assignments (id, employee_id, role_code, warehouse_assignment_id, warehouse_id) VALUES (?, ?, ?, ?, ?)",
                uuid(), employee, "SUPER_ADMIN", warehouseAssignment, warehouse));
    }

    @Test
    @Transactional
    void revokingAndReassigningWarehouseAccessClosesOldRolesAndPreservesHistory() {
        byte[] employee = uuid();
        byte[] warehouse = uuid();
        byte[] oldAssignment = uuid();
        insertEmployee(employee, "SF-IT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                "it-" + UUID.randomUUID() + "@stockflow.test", "ACTIVE");
        jdbc.update("INSERT INTO warehouses (id, warehouse_code, name) VALUES (?, ?, ?)", warehouse,
                "WH-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(), "Integration warehouse");
        jdbc.update("INSERT INTO employee_warehouse_assignments (id, employee_id, warehouse_id) VALUES (?, ?, ?)", oldAssignment, employee, warehouse);
        insertWarehouseRole(employee, "INVENTORY_MANAGER", oldAssignment);

        jdbc.update("UPDATE employee_warehouse_assignments SET revoked_at = UTC_TIMESTAMP(6) WHERE id = ?", oldAssignment);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_role_assignments r JOIN employee_warehouse_assignments w ON w.employee_id = r.employee_id AND w.id = r.warehouse_assignment_id WHERE r.employee_id = ? AND r.role_code = 'INVENTORY_MANAGER' AND r.revoked_at IS NULL AND w.revoked_at IS NULL", Integer.class, employee)).isZero();

        byte[] newAssignment = uuid();
        jdbc.update("INSERT INTO employee_warehouse_assignments (id, employee_id, warehouse_id) VALUES (?, ?, ?)", newAssignment, employee, warehouse);
        assertSqlConstraintViolation(() -> insertWarehouseRole(employee, "INVENTORY_MANAGER", newAssignment));
        jdbc.update("UPDATE employee_role_assignments SET revoked_at = UTC_TIMESTAMP(6) WHERE employee_id = ? AND warehouse_assignment_id = ? AND revoked_at IS NULL", employee, oldAssignment);
        insertWarehouseRole(employee, "INVENTORY_MANAGER", newAssignment);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_role_assignments WHERE employee_id = ? AND role_code = 'INVENTORY_MANAGER'", Integer.class, employee)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_role_assignments WHERE employee_id = ? AND role_code = 'INVENTORY_MANAGER' AND revoked_at IS NULL", Integer.class, employee)).isEqualTo(1);
    }

    private void insertEmployee(byte[] id, String code, String email, String lifecycle) {
        jdbc.update("INSERT INTO employees (id, employee_code, email, first_name, lifecycle_status) VALUES (?, ?, ?, ?, ?)",
                id, code, email, "Integration", lifecycle);
    }

    private void insertWarehouseRole(byte[] employeeId, String roleCode, byte[] warehouseAssignmentId) {
        byte[] warehouseId = jdbc.queryForObject("SELECT warehouse_id FROM employee_warehouse_assignments WHERE id = ?", byte[].class, warehouseAssignmentId);
        jdbc.update("INSERT INTO employee_role_assignments (id, employee_id, role_code, warehouse_assignment_id, warehouse_id) VALUES (?, ?, ?, ?, ?)",
                uuid(), employeeId, roleCode, warehouseAssignmentId, warehouseId);
    }

    private void assertSqlConstraintViolation(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation) {
        assertThatThrownBy(operation).hasRootCauseInstanceOf(java.sql.SQLException.class);
    }

    private byte[] uuid() {
        UUID value = UUID.randomUUID();
        return java.nio.ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
    }
}
