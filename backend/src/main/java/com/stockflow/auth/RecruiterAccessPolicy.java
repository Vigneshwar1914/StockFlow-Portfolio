package com.stockflow.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Immutable identity and effective-permission policy for the shared synthetic recruiter account. */
@Component
public class RecruiterAccessPolicy {
    private static final Duration EMPLOYEE_ABSOLUTE_LIFETIME = Duration.ofHours(8);
    private static final Duration EMPLOYEE_IDLE_TIMEOUT = Duration.ofMinutes(30);
    private static final int EMPLOYEE_MAX_SESSIONS = 3;

    private static final Duration RECRUITER_ABSOLUTE_LIFETIME = Duration.ofMinutes(60);
    private static final Duration RECRUITER_IDLE_TIMEOUT = Duration.ofMinutes(15);
    private static final int RECRUITER_MAX_SESSIONS = 10;

    private final JdbcTemplate jdbc;
    private final boolean enabled;
    private final UUID recruiterEmployeeId;
    private final Set<UUID> warehouseIds;

    @org.springframework.beans.factory.annotation.Autowired
    public RecruiterAccessPolicy(JdbcTemplate jdbc,
            @Value("${stockflow.auth.recruiter.enabled:false}") boolean enabled,
            @Value("${stockflow.auth.recruiter.employee-id:}") String employeeId,
            @Value("${stockflow.auth.recruiter.warehouse-ids:}") String warehouseIds) {
        this(jdbc, enabled, parseEmployeeId(employeeId), parseWarehouseIds(warehouseIds));
    }

    RecruiterAccessPolicy(JdbcTemplate jdbc, boolean enabled, UUID recruiterEmployeeId, Set<UUID> warehouseIds) {
        this.jdbc = jdbc;
        this.enabled = enabled;
        this.recruiterEmployeeId = recruiterEmployeeId;
        this.warehouseIds = Set.copyOf(warehouseIds);
        if (enabled && (recruiterEmployeeId == null || this.warehouseIds.size() != 2)) {
            throw new IllegalStateException("Enabled recruiter access requires one employee UUID and exactly two warehouse UUIDs.");
        }
    }

    static RecruiterAccessPolicy disabled(JdbcTemplate jdbc) {
        return new RecruiterAccessPolicy(jdbc, false, null, Set.of());
    }

    public boolean isConfiguredRecruiter(UUID employeeId) {
        return recruiterEmployeeId != null && recruiterEmployeeId.equals(employeeId);
    }

    public boolean accessPermitted(UUID employeeId) {
        if (!isConfiguredRecruiter(employeeId)) return true;
        return enabled && hasReadOnlyPermissions(employeeId);
    }

    public boolean hasReadOnlyPermissions(UUID employeeId) {
        if (!isConfiguredRecruiter(employeeId)) return true;
        if (warehouseIds.size() != 2) return false;
        UUID[] expected = warehouseIds.toArray(UUID[]::new);
        PermissionCounts counts = jdbc.queryForObject("""
                SELECT
                  (SELECT COUNT(*) FROM employee_role_assignments r
                   JOIN employee_warehouse_assignments w ON w.employee_id=r.employee_id AND w.id=r.warehouse_assignment_id
                   WHERE r.employee_id=? AND r.role_code='AUDITOR' AND r.active_marker=1 AND w.active_marker=1
                     AND r.warehouse_id=w.warehouse_id AND r.warehouse_id IN (?,?)) AS allowed_roles,
                  (SELECT COUNT(*) FROM employee_role_assignments r
                   WHERE r.employee_id=? AND r.active_marker=1) AS active_roles,
                  (SELECT COUNT(*) FROM employee_warehouse_assignments w
                   WHERE w.employee_id=? AND w.active_marker=1) AS active_warehouses,
                  (SELECT COUNT(*) FROM employee_global_grants g
                   WHERE g.employee_id=? AND g.active_marker=1) AS active_globals
                """, (rs, row) -> new PermissionCounts(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4)),
                bytes(employeeId), bytes(expected[0]), bytes(expected[1]), bytes(employeeId), bytes(employeeId), bytes(employeeId));
        return counts.allowedRoles() == 2 && counts.activeRoles() == 2
                && counts.activeWarehouses() == 2 && counts.activeGlobalGrants() == 0;
    }

    public boolean allowsWarehouse(UUID employeeId, UUID warehouseId) {
        return !isConfiguredRecruiter(employeeId) || warehouseId != null && warehouseIds.contains(warehouseId);
    }

    public SessionLimits sessionLimits(UUID employeeId) {
        return isConfiguredRecruiter(employeeId)
                ? new SessionLimits(RECRUITER_MAX_SESSIONS, RECRUITER_ABSOLUTE_LIFETIME, RECRUITER_IDLE_TIMEOUT)
                : new SessionLimits(EMPLOYEE_MAX_SESSIONS, EMPLOYEE_ABSOLUTE_LIFETIME, EMPLOYEE_IDLE_TIMEOUT);
    }

    UUID recruiterEmployeeId() { return recruiterEmployeeId; }

    private static UUID parseEmployeeId(String value) {
        return value == null || value.isBlank() ? null : UUID.fromString(value.strip());
    }

    private static Set<UUID> parseWarehouseIds(String values) {
        if (values == null || values.isBlank()) return Set.of();
        Set<UUID> ids = Arrays.stream(values.split(","))
                .map(String::strip).filter(value -> !value.isEmpty()).map(UUID::fromString).collect(Collectors.toSet());
        if (ids.size() != Arrays.stream(values.split(",")).map(String::strip).filter(value -> !value.isEmpty()).count()) {
            throw new IllegalArgumentException("Recruiter warehouse UUIDs must be unique.");
        }
        return ids;
    }

    private static byte[] bytes(UUID id) { return LoginThrottleService.bytes(id); }

    public record SessionLimits(int maximumSessions, Duration absoluteLifetime, Duration idleTimeout) { }
    private record PermissionCounts(int allowedRoles, int activeRoles, int activeWarehouses, int activeGlobalGrants) { }
}
