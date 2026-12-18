package com.stockflow.employee;

import com.stockflow.auth.AuthenticationSessionService;
import com.stockflow.auth.RecruiterAccessPolicy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.UUID;

@Service
public class CurrentEmployeeService {
    private final EmployeeRepository employees;
    private final AuthenticationSessionService sessions;
    private final JdbcTemplate jdbc;
    private final AuthorizationService authorization;
    private final RecruiterAccessPolicy recruiterAccess;

    CurrentEmployeeService(EmployeeRepository employees, AuthenticationSessionService sessions, JdbcTemplate jdbc,
                           AuthorizationService authorization, RecruiterAccessPolicy recruiterAccess) {
        this.employees = employees;
        this.sessions = sessions;
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.recruiterAccess = recruiterAccess;
    }

    @Transactional
    public CurrentEmployee current(Jwt principal) {
        UUID employeeId;
        UUID sessionId;
        Long version;
        try {
            employeeId = UUID.fromString(principal.getSubject());
            sessionId = UUID.fromString(principal.getClaimAsString("sid"));
            version = principal.getClaim("authorization_version");
        } catch (RuntimeException malformed) {
            throw denied();
        }
        if (version == null || !sessions.isCurrent(sessionId, employeeId, version)) throw denied();
        Employee employee = employees.findById(employeeId).orElseThrow(CurrentEmployeeService::denied);
        var roles = jdbc.query("SELECT role_code, warehouse_id FROM employee_role_assignments "
                        + "WHERE employee_id=? AND active_marker=1 ORDER BY role_code, warehouse_id",
                (rs, row) -> new RoleScope(EmployeeAccessStore.Role.valueOf(rs.getString(1)),
                        EmployeeAccessStore.uuid(rs.getBytes(2))), bytes(employeeId));
        return new CurrentEmployee(employee.getId(), employee.getEmployeeCode(), employee.getEmail(), employee.getFirstName(),
                employee.getLastName(), roles, authorization.effectiveGlobalCapabilities(principal),
                recruiterAccess.isConfiguredRecruiter(employeeId));
    }

    private static byte[] bytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }
    private static AccessDeniedException denied() { return new AccessDeniedException("Current employee is unavailable."); }

    public record RoleScope(EmployeeAccessStore.Role role, UUID warehouseId) { }
    public record CurrentEmployee(UUID id, String employeeCode, String email, String firstName, String lastName,
                                  List<RoleScope> roles, java.util.Set<AuthorizationService.GlobalCapability> globalCapabilities,
                                  boolean restrictedAccount) { }
}
