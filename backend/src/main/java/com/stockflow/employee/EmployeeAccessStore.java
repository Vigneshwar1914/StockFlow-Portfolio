package com.stockflow.employee;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

@Repository
class EmployeeAccessStore {
    enum Role { SUPER_ADMIN, INVENTORY_MANAGER, PROCUREMENT_MANAGER, WAREHOUSE_STAFF, SALES_MANAGER, AUDITOR }

    record Assignment(UUID id, String role, UUID warehouseId, Instant assignedAt, Instant revokedAt,
                      UUID assignedBy, UUID revokedBy) { }

    private final JdbcClient jdbc;

    EmployeeAccessStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    void lockAdministration() {
        jdbc.sql("SELECT role_code FROM roles WHERE role_code = 'SUPER_ADMIN' FOR UPDATE").query(String.class).single();
    }

    boolean isSuperAdmin(UUID employee) {
        return jdbc.sql("SELECT id FROM employee_role_assignments WHERE employee_id = ? "
                        + "AND role_code = 'SUPER_ADMIN' AND active_marker = 1 FOR UPDATE")
                .param(bytes(employee)).query(byte[].class).optional().isPresent();
    }

    boolean eligibleSuperAdminExists() {
        return jdbc.sql("""
                SELECT e.id FROM employees e JOIN employee_role_assignments r ON r.employee_id = e.id
                WHERE r.role_code = 'SUPER_ADMIN' AND r.active_marker = 1
                  AND e.lifecycle_status = 'ACTIVE' AND e.account_locked = FALSE LIMIT 1 FOR UPDATE
                """).query(byte[].class).optional().isPresent();
    }

    boolean hasCredentials(UUID employee) {
        return jdbc.sql("SELECT employee_id FROM employee_credentials WHERE employee_id = ? FOR UPDATE")
                .param(bytes(employee)).query(byte[].class).optional().isPresent();
    }

    boolean warehouseExists(UUID warehouse) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM warehouses WHERE id = ?)")
                .param(bytes(warehouse)).query(Boolean.class).single();
    }

    UUID activeWarehouseAssignment(UUID employee, UUID warehouse) {
        return jdbc.sql("SELECT id FROM employee_warehouse_assignments WHERE employee_id = ? AND warehouse_id = ? AND active_marker = 1 FOR UPDATE")
                .params(bytes(employee), bytes(warehouse)).query(byte[].class).optional().map(EmployeeAccessStore::uuid).orElse(null);
    }

    List<Role> activeRoles(UUID employee) {
        return jdbc.sql("SELECT role_code FROM employee_role_assignments WHERE employee_id = ? AND active_marker = 1 FOR UPDATE")
                .param(bytes(employee)).query(String.class).list().stream().map(Role::valueOf).toList();
    }

    boolean hasRole(UUID employee, Role role, UUID warehouse) {
        return jdbc.sql("SELECT id FROM employee_role_assignments WHERE employee_id = ? "
                        + "AND role_code = ? AND warehouse_id <=> ? AND active_marker = 1 FOR UPDATE")
                .params(bytes(employee), role.name(), bytes(warehouse)).query(byte[].class).optional().isPresent();
    }

    boolean hasWarehouseReadRole(UUID employee, UUID warehouse) {
        return jdbc.sql("SELECT id FROM employee_role_assignments WHERE employee_id=? AND warehouse_id=? AND role_code IN ('INVENTORY_MANAGER','PROCUREMENT_MANAGER','WAREHOUSE_STAFF','SALES_MANAGER','AUDITOR') AND active_marker=1 FOR UPDATE")
                .params(bytes(employee), bytes(warehouse)).query(byte[].class).optional().isPresent();
    }

    boolean hasGlobalGrant(UUID employee, Role role) {
        return jdbc.sql("SELECT id FROM employee_global_grants WHERE employee_id=? AND role_code=? AND active_marker=1 FOR UPDATE")
                .params(bytes(employee), role.name()).query(byte[].class).optional().isPresent();
    }

    boolean hasGlobalCapability(UUID employee, String capability) {
        return jdbc.sql("""
                SELECT g.id FROM employee_global_grants g JOIN global_role_capabilities c ON c.role_code=g.role_code
                WHERE g.employee_id=? AND c.capability_code=? AND g.active_marker=1 FOR UPDATE
                """).params(bytes(employee), capability).query(byte[].class).optional().isPresent();
    }

    List<Role> activeGlobalRoles(UUID employee) {
        return jdbc.sql("SELECT role_code FROM employee_global_grants WHERE employee_id=? AND active_marker=1 FOR UPDATE")
                .param(bytes(employee)).query(String.class).list().stream().map(Role::valueOf).toList();
    }

    UUID grantGlobalRole(UUID employee, Role role, UUID actor, String reason) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,?,?)")
                .params(bytes(id),bytes(employee),role.name(),bytes(actor)).update();
        jdbc.sql("INSERT INTO global_grant_audit(id,grant_id,employee_id,role_code,action,actor_employee_id,reason,occurred_at) "
                        + "VALUES(?,?,?,?,?,?,?,CURRENT_TIMESTAMP(6))")
                .params(bytes(UUID.randomUUID()),bytes(id),bytes(employee),role.name(),"GRANTED",bytes(actor),reason).update();
        return id;
    }

    int revokeGlobalRole(UUID employee, UUID grant, UUID actor, String reason) {
        int changed = jdbc.sql("UPDATE employee_global_grants SET revoked_at=CURRENT_TIMESTAMP(6),revoked_by=?,version=version+1 "
                + "WHERE employee_id=? AND id=? AND active_marker=1").params(bytes(actor),bytes(employee),bytes(grant)).update();
        if (changed == 1) {
            String role = jdbc.sql("SELECT role_code FROM employee_global_grants WHERE id=?").param(bytes(grant)).query(String.class).single();
            jdbc.sql("INSERT INTO global_grant_audit(id,grant_id,employee_id,role_code,action,actor_employee_id,reason,occurred_at) "
                            + "VALUES(?,?,?,?,?,?,?,CURRENT_TIMESTAMP(6))")
                    .params(bytes(UUID.randomUUID()),bytes(grant),bytes(employee),role,"REVOKED",bytes(actor),reason).update();
        }
        return changed;
    }

    List<GlobalGrant> globalGrantHistory(UUID employee) {
        return jdbc.sql("SELECT g.id,g.role_code,g.granted_at,g.revoked_at,g.granted_by,g.revoked_by "
                        + "FROM employee_global_grants g WHERE g.employee_id=? ORDER BY g.granted_at DESC,g.id")
                .param(bytes(employee)).query((rs,n)->new GlobalGrant(uuid(rs.getBytes(1)),Role.valueOf(rs.getString(2)),
                        rs.getTimestamp(3).toInstant(),rs.getTimestamp(4)==null?null:rs.getTimestamp(4).toInstant(),
                        uuid(rs.getBytes(5)),uuid(rs.getBytes(6)))).list();
    }

    record GlobalGrant(UUID id, Role role, Instant grantedAt, Instant revokedAt, UUID grantedBy, UUID revokedBy) { }

    UUID grantWarehouse(UUID employee, UUID warehouse, UUID actor) {
        lockWarehouseAdministration();
        ensureWarehouseAssignable(warehouse);
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO employee_warehouse_assignments(id, employee_id, warehouse_id, assigned_by) VALUES (?,?,?,?)")
                .params(bytes(id), bytes(employee), bytes(warehouse), bytes(actor)).update();
        return id;
    }

    UUID grantRole(UUID employee, Role role, UUID warehouse, UUID warehouseAssignment, UUID actor) {
        if (warehouse != null) { lockWarehouseAdministration(); ensureWarehouseAssignable(warehouse); }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO employee_role_assignments(id, employee_id, role_code, warehouse_id, warehouse_assignment_id, assigned_by)
                VALUES (?,?,?,?,?,?)
                """).params(bytes(id), bytes(employee), role.name(), bytes(warehouse), bytes(warehouseAssignment), bytes(actor)).update();
        return id;
    }

    int revokeRole(UUID employee, UUID assignment, UUID actor) {
        return jdbc.sql("""
                UPDATE employee_role_assignments SET revoked_at = CURRENT_TIMESTAMP(6), revoked_by = ?, version = version + 1
                WHERE employee_id = ? AND id = ? AND active_marker = 1
                """).params(bytes(actor), bytes(employee), bytes(assignment)).update();
    }

    int revokeWarehouse(UUID employee, UUID assignment, UUID actor) {
        lockWarehouseAdministration();
        warehouseOfAssignment(employee,assignment);
        jdbc.sql("""
                UPDATE employee_role_assignments SET revoked_at = CURRENT_TIMESTAMP(6), revoked_by = ?, version = version + 1
                WHERE employee_id = ? AND warehouse_assignment_id = ? AND active_marker = 1
                """).params(bytes(actor), bytes(employee), bytes(assignment)).update();
        return jdbc.sql("""
                UPDATE employee_warehouse_assignments SET revoked_at = CURRENT_TIMESTAMP(6), revoked_by = ?, version = version + 1
                WHERE employee_id = ? AND id = ? AND active_marker = 1
                """).params(bytes(actor), bytes(employee), bytes(assignment)).update();
    }

    UUID warehouseOfAssignment(UUID employee,UUID assignment) {
        return jdbc.sql("SELECT warehouse_id FROM employee_warehouse_assignments WHERE employee_id=? AND id=?")
                .params(bytes(employee),bytes(assignment)).query(byte[].class).optional().map(EmployeeAccessStore::uuid).orElse(null);
    }

    UUID warehouseOfRoleAssignment(UUID employee,UUID assignment) {
        return jdbc.sql("SELECT warehouse_id FROM employee_role_assignments WHERE employee_id=? AND id=?")
                .params(bytes(employee),bytes(assignment)).query(byte[].class).optional().map(EmployeeAccessStore::uuid).orElse(null);
    }

    void revokeAll(UUID employee, UUID actor) {
        lockWarehouseAdministration();
        jdbc.sql("""
                INSERT INTO global_grant_audit(id,grant_id,employee_id,role_code,action,actor_employee_id,reason,occurred_at)
                SELECT UUID_TO_BIN(UUID()),id,employee_id,role_code,'REVOKED',?, 'EMPLOYEE_DEACTIVATED', CURRENT_TIMESTAMP(6)
                FROM employee_global_grants WHERE employee_id=? AND active_marker=1
                """).params(bytes(actor),bytes(employee)).update();
        jdbc.sql("UPDATE employee_global_grants SET revoked_at=CURRENT_TIMESTAMP(6),revoked_by=?,version=version+1 WHERE employee_id=? AND active_marker=1")
                .params(bytes(actor),bytes(employee)).update();
        jdbc.sql("""
                UPDATE employee_role_assignments SET revoked_at = CURRENT_TIMESTAMP(6), revoked_by = ?, version = version + 1
                WHERE employee_id = ? AND active_marker = 1
                """).params(bytes(actor), bytes(employee)).update();
        jdbc.sql("""
                UPDATE employee_warehouse_assignments SET revoked_at = CURRENT_TIMESTAMP(6), revoked_by = ?, version = version + 1
                WHERE employee_id = ? AND active_marker = 1
                """).params(bytes(actor), bytes(employee)).update();
    }

    void lockWarehouseAdministration() {
        jdbc.sql("SELECT lock_version FROM warehouse_organization_lock WHERE lock_key='LIFECYCLE' FOR UPDATE").query(Long.class).single();
    }

    private void ensureWarehouseAssignable(UUID warehouse) {
        String status=jdbc.sql("SELECT lifecycle_status FROM warehouses WHERE id=? FOR UPDATE").param(bytes(warehouse)).query(String.class).optional().orElse(null);
        if(status==null) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND,"Warehouse not found.");
        if(!status.equals("DRAFT")&&!status.equals("ACTIVE")) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"New employee assignments are allowed only for draft or active warehouses.");
    }

    List<Assignment> history(UUID employee) {
        return jdbc.sql("""
                SELECT id, role_code, warehouse_id, assigned_at, revoked_at, assigned_by, revoked_by
                FROM employee_role_assignments WHERE employee_id = :id
                UNION ALL
                SELECT id, NULL, warehouse_id, assigned_at, revoked_at, assigned_by, revoked_by
                FROM employee_warehouse_assignments WHERE employee_id = :id
                ORDER BY assigned_at DESC, id
                """).param("id", bytes(employee)).query((rs, row) -> {
            var revoked = rs.getTimestamp(5);
            return new Assignment(uuid(rs.getBytes(1)), rs.getString(2), uuid(rs.getBytes(3)),
                    rs.getTimestamp(4).toInstant(), revoked == null ? null : revoked.toInstant(),
                    uuid(rs.getBytes(6)), uuid(rs.getBytes(7)));
        }).list();
    }

    EmployeeManagementService.EmployeePage list(String search, EmployeeLifecycleStatus lifecycle, Role role,
                                                UUID warehouse, int page, int size) {
        StringBuilder filter = new StringBuilder(" FROM employees e WHERE 1=1");
        var parameters = new HashMap<String, Object>();
        if (search != null && !search.isBlank()) {
            filter.append("""
                     AND (LOWER(e.employee_code) LIKE :search ESCAPE '!' OR LOWER(e.email) LIKE :search ESCAPE '!'
                       OR LOWER(CONCAT_WS(' ', e.first_name, e.last_name)) LIKE :search ESCAPE '!')
                    """);
            parameters.put("search", "%" + search.strip().toLowerCase(java.util.Locale.ROOT)
                    .replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        if (lifecycle != null) {
            filter.append(" AND e.lifecycle_status = :lifecycle");
            parameters.put("lifecycle", lifecycle.name());
        }
        if (warehouse != null) {
            filter.append("""
                     AND EXISTS (SELECT 1 FROM employee_warehouse_assignments w
                                 WHERE w.employee_id = e.id AND w.warehouse_id = :warehouse AND w.active_marker = 1)
                    """);
            parameters.put("warehouse", bytes(warehouse));
        }
        if (role != null) {
            filter.append("""
                     AND EXISTS (SELECT 1 FROM employee_role_assignments r
                       LEFT JOIN employee_warehouse_assignments w ON w.employee_id = r.employee_id AND w.id = r.warehouse_assignment_id
                       WHERE r.employee_id = e.id AND r.role_code = :role AND r.active_marker = 1
                         AND (r.warehouse_assignment_id IS NULL OR w.active_marker = 1)
                    """);
            if (warehouse != null && role != Role.SUPER_ADMIN) filter.append(" AND r.warehouse_id = :warehouse");
            filter.append(")");
            parameters.put("role", role.name());
        }
        long total = jdbc.sql("SELECT COUNT(*)" + filter).params(parameters).query(Long.class).single();
        parameters.put("limit", size);
        parameters.put("offset", (long) page * size);
        var items = jdbc.sql("""
                SELECT e.id, e.employee_code, e.email, e.first_name, e.last_name, e.phone, e.designation,
                       e.lifecycle_status, e.account_locked
                """ + filter + " ORDER BY e.employee_code, e.id LIMIT :limit OFFSET :offset")
                .params(parameters).query((rs, row) -> new EmployeeManagementService.EmployeeDetails(uuid(rs.getBytes(1)),
                        rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
                        EmployeeLifecycleStatus.valueOf(rs.getString(8)), rs.getBoolean(9))).list();
        return new EmployeeManagementService.EmployeePage(items, page, size, total);
    }

    static byte[] bytes(UUID id) {
        return id == null ? null : ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    static UUID uuid(byte[] bytes) {
        if (bytes == null) return null;
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        return new UUID(buffer.getLong(), buffer.getLong());
    }
}
