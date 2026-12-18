package com.stockflow.employee;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.stockflow.auth.AuthenticationSessionService;
import com.stockflow.auth.RecruiterAccessPolicy;
import com.stockflow.auth.SessionRevocationReason;
import com.stockflow.platform.audit.SecurityAuditService;
import com.stockflow.warehouse.WarehouseService;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

import static com.stockflow.employee.EmployeeAccessStore.Role;
import static com.stockflow.employee.EmployeeLifecycleStatus.ACTIVE;
import static com.stockflow.employee.EmployeeLifecycleStatus.DEACTIVATED;
import static com.stockflow.employee.EmployeeLifecycleStatus.PENDING_ACTIVATION;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class EmployeeManagementService {
    private final EmployeeRepository employees;
    private final EmployeeAccessStore access;
    private final AuthenticationSessionService sessions;
    private final Validator validator;
    private final AccountLifecycle accounts;
    private final SecurityAuditService audit;
    private final WarehouseService warehouses;
    private final RecruiterAccessPolicy recruiterAccess;

    EmployeeManagementService(EmployeeRepository employees, EmployeeAccessStore access,
                              AuthenticationSessionService sessions, Validator validator, AccountLifecycle accounts,
                              SecurityAuditService audit, WarehouseService warehouses, RecruiterAccessPolicy recruiterAccess) {
        this.employees = employees;
        this.access = access;
        this.sessions = sessions;
        this.validator = validator;
        this.accounts = accounts;
        this.audit = audit;
        this.warehouses = warehouses;
        this.recruiterAccess = recruiterAccess;
    }

    public EmployeeDetails create(Jwt principal, CreateEmployee input) {
        UUID actor = administrator(principal);
        if (input == null) throw new IllegalArgumentException("Employee fields are required.");
        var normalized = new CreateEmployee(input.employeeCode() == null ? null : input.employeeCode().strip().toUpperCase(java.util.Locale.ROOT),
                input.email() == null ? null : input.email().strip().toLowerCase(java.util.Locale.ROOT), input.firstName(),
                input.lastName(), input.phone(), input.designation());
        validate(normalized);
        Employee employee = new Employee(normalized.employeeCode(), normalized.email(), normalized.firstName());
        employee.updateProfile(normalized.firstName().strip(), normalized.lastName(), normalized.phone(), normalized.designation());
        try {
            EmployeeDetails created = EmployeeDetails.from(employees.saveAndFlush(employee));
            audit.record(SecurityAuditService.Event.EMPLOYEE_CREATED, SecurityAuditService.Outcome.SUCCEEDED,
                    actor, created.id(), null);
            return created;
        } catch (DataIntegrityViolationException conflict) {
            throw conflict("Employee code or email is already in use.");
        }
    }

    public EmployeeDetails details(Jwt principal, UUID employeeId) {
        administrator(principal);
        return EmployeeDetails.from(find(employeeId));
    }

    public EmployeePage list(Jwt principal, String search, EmployeeLifecycleStatus lifecycle, Role role,
                             UUID warehouse, int page, int size) {
        administrator(principal);
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Invalid page or page size (1–100).");
        if (search != null && search.length() > 254) throw new IllegalArgumentException("Search is too long.");
        return access.list(search, lifecycle, role, warehouse, page, size);
    }

    public EmployeeDetails update(Jwt principal, UUID employeeId, Profile input) {
        UUID actor = administrator(principal);
        validate(input);
        Employee employee = lockEmployee(employeeId);
        employee.updateProfile(input.firstName().strip(), input.lastName(), input.phone(), input.designation());
        employees.flush();
        audit.record(SecurityAuditService.Event.EMPLOYEE_PROFILE_CHANGED, SecurityAuditService.Outcome.SUCCEEDED,
                actor, employeeId, null);
        return EmployeeDetails.from(employee);
    }

    public void deactivate(Jwt principal, UUID employeeId) {
        UUID actor = administrator(principal);
        access.lockWarehouseAdministration();
        warehouses.clearPrimaryManagerForEmployee(employeeId, actor, null);
        Employee employee = accessTarget(actor, employeeId);
        if (employee.getLifecycleStatus() == DEACTIVATED) return;
        employee.changeLifecycle(DEACTIVATED);
        access.revokeAll(employeeId, actor);
        invalidate(employee, SessionRevocationReason.ACCOUNT_DEACTIVATED);
        requireEligibleSuperAdmin();
        audit.record(SecurityAuditService.Event.EMPLOYEE_DEACTIVATED, SecurityAuditService.Outcome.SUCCEEDED,
                actor, employeeId, null);
    }

    public void reactivate(Jwt principal, UUID employeeId) {
        UUID actor = administrator(principal);
        Employee employee = accessTarget(actor, employeeId);
        if (employee.getLifecycleStatus() != DEACTIVATED) throw conflict("Employee is not deactivated.");
        employee.changeLifecycle(access.hasCredentials(employeeId) ? ACTIVE : PENDING_ACTIVATION);
        invalidate(employee, SessionRevocationReason.AUTHORIZATION_CHANGED);
        audit.record(SecurityAuditService.Event.EMPLOYEE_REACTIVATED, SecurityAuditService.Outcome.SUCCEEDED,
                actor, employeeId, null);
    }

    public void setLocked(Jwt principal, UUID employeeId, boolean locked) {
        UUID actor=administrator(principal);
        if(locked) { access.lockWarehouseAdministration(); warehouses.clearPrimaryManagerForEmployee(employeeId,actor,null); }
        Employee employee = accessTarget(actor, employeeId);
        if (employee.isAccountLocked() == locked) return;
        employee.setAdministrativeLock(locked);
        invalidate(employee, SessionRevocationReason.AUTHORIZATION_CHANGED);
        if (locked) requireEligibleSuperAdmin();
        audit.record(locked ? SecurityAuditService.Event.EMPLOYEE_LOCKED : SecurityAuditService.Event.EMPLOYEE_UNLOCKED,
                SecurityAuditService.Outcome.SUCCEEDED, actorIdForAudit(principal), employeeId, null);
    }

    public UUID grantWarehouse(Jwt principal, UUID employeeId, UUID warehouse) {
        UUID actor = administrator(principal);
        access.lockWarehouseAdministration();
        Employee employee = assignable(actor, employeeId);
        if (warehouse == null) throw new IllegalArgumentException("Warehouse is required.");
        if (!recruiterAccess.allowsWarehouse(employeeId, warehouse)) {
            throw conflict("The recruiter account may only be assigned to its configured synthetic warehouses.");
        }
        if (!access.warehouseExists(warehouse)) throw notFound("Warehouse");
        if (access.activeWarehouseAssignment(employeeId, warehouse) != null) throw conflict("Warehouse assignment already exists.");
        UUID id = access.grantWarehouse(employeeId, warehouse, actor);
        invalidate(employee, SessionRevocationReason.AUTHORIZATION_CHANGED);
        audit.record(SecurityAuditService.Event.WAREHOUSE_ASSIGNED, SecurityAuditService.Outcome.SUCCEEDED,
                actor, employeeId, null);
        return id;
    }

    public UUID grantRole(Jwt principal, UUID employeeId, Role role, UUID warehouse) {
        UUID actor = administrator(principal);
        if(warehouse!=null) access.lockWarehouseAdministration();
        Employee employee = assignable(actor, employeeId);
        if (role == null || (role == Role.SUPER_ADMIN) != (warehouse == null)) {
            throw new IllegalArgumentException("Organization-wide roles require no warehouse and warehouse roles require one.");
        }
        if (recruiterAccess.isConfiguredRecruiter(employeeId)
                && (role != Role.AUDITOR || !recruiterAccess.allowsWarehouse(employeeId, warehouse))) {
            throw conflict("The recruiter account may receive only configured warehouse Auditor assignments.");
        }
        UUID scope = warehouse == null ? null : access.activeWarehouseAssignment(employeeId, warehouse);
        if (warehouse != null && scope == null) throw conflict("An active warehouse assignment is required.");
        List<Role> active = access.activeRoles(employeeId);
        List<Role> activeGlobal = access.activeGlobalRoles(employeeId);
        if (java.util.stream.Stream.concat(active.stream(), activeGlobal.stream())
                .anyMatch(existing -> (existing == Role.AUDITOR) != (role == Role.AUDITOR))) {
            throw conflict("Auditor access cannot be combined with other roles.");
        }
        if (access.hasRole(employeeId, role, warehouse)) throw conflict("Role assignment already exists.");
        UUID id = access.grantRole(employeeId, role, warehouse, scope, actor);
        invalidate(employee, SessionRevocationReason.AUTHORIZATION_CHANGED);
        audit.record(SecurityAuditService.Event.ROLE_ASSIGNED, SecurityAuditService.Outcome.SUCCEEDED,
                actor, employeeId, null);
        return id;
    }

    public void revokeRole(Jwt principal, UUID employeeId, UUID assignment) {
        UUID actor = administrator(principal);
        access.lockWarehouseAdministration();
        UUID assignedWarehouse=access.warehouseOfRoleAssignment(employeeId,assignment);
        if(assignedWarehouse!=null) warehouses.clearPrimaryManagerForEmployee(employeeId,actor,assignedWarehouse);
        Employee employee = accessTarget(actor, employeeId);
        if (access.revokeRole(employeeId, assignment, actor) == 0) throw notFound("Active role assignment");
        invalidate(employee, SessionRevocationReason.AUTHORIZATION_CHANGED);
        requireEligibleSuperAdmin();
        audit.record(SecurityAuditService.Event.ROLE_REVOKED, SecurityAuditService.Outcome.SUCCEEDED,
                actor, employeeId, null);
    }

    public void revokeWarehouse(Jwt principal, UUID employeeId, UUID assignment) {
        UUID actor = administrator(principal);
        access.lockWarehouseAdministration();
        UUID assignedWarehouse=access.warehouseOfAssignment(employeeId,assignment);
        if(assignedWarehouse!=null) warehouses.clearPrimaryManagerForEmployee(employeeId,actor,assignedWarehouse);
        Employee employee = accessTarget(actor, employeeId);
        if (access.revokeWarehouse(employeeId, assignment, actor) == 0) throw notFound("Active warehouse assignment");
        invalidate(employee, SessionRevocationReason.AUTHORIZATION_CHANGED);
        audit.record(SecurityAuditService.Event.WAREHOUSE_REVOKED, SecurityAuditService.Outcome.SUCCEEDED,
                actor, employeeId, null);
    }

    public void resendActivation(Jwt principal, UUID employeeId) {
        UUID actor = administrator(principal);
        Employee employee = accessTarget(actor, employeeId);
        if (employee.getLifecycleStatus() != PENDING_ACTIVATION || employee.isAccountLocked()) {
            throw conflict("Employee is not eligible for activation.");
        }
        accounts.requestActivationForEmployee(employee.getEmail());
    }

    public void revokeSessions(Jwt principal, UUID employeeId) {
        UUID actor = administrator(principal);
        Employee employee = accessTarget(actor, employeeId);
        invalidate(employee, SessionRevocationReason.AUTHORIZATION_CHANGED);
        audit.record(SecurityAuditService.Event.SESSION_REVOKED, SecurityAuditService.Outcome.SUCCEEDED,
                actor, employeeId, null);
    }

    public List<EmployeeAccessStore.Assignment> history(Jwt principal, UUID employeeId) {
        administrator(principal);
        find(employeeId);
        return access.history(employeeId);
    }

    private UUID administrator(Jwt principal) {
        UUID id = actorId(principal);
        access.lockAdministration();
        employees.findForCredentialWrite(id).orElseThrow(EmployeeManagementService::denied);
        try {
            Long version = principal.getClaim("authorization_version");
            UUID session = UUID.fromString(principal.getClaimAsString("sid"));
            if (version == null || !sessions.isCurrentForUpdate(session, id, version) || !access.isSuperAdmin(id)) {
                throw denied();
            }
            return id;
        } catch (IllegalArgumentException | NullPointerException | ClassCastException malformed) {
            throw denied();
        }
    }

    private static UUID actorId(Jwt principal) {
        if (principal == null || principal.getSubject() == null) throw denied();
        try {
            return UUID.fromString(principal.getSubject());
        } catch (IllegalArgumentException malformed) {
            throw denied();
        }
    }

    private static AccessDeniedException denied() { return new AccessDeniedException("Employee administration is forbidden."); }

    private static UUID actorIdForAudit(Jwt principal) { return UUID.fromString(principal.getSubject()); }

    private Employee accessTarget(UUID actor, UUID target) {
        if (actor.equals(target)) throw denied();
        return lockEmployee(target);
    }

    private Employee assignable(UUID actor, UUID target) {
        Employee employee = accessTarget(actor, target);
        if (employee.getLifecycleStatus() == DEACTIVATED) throw conflict("Employee is deactivated.");
        return employee;
    }

    private void invalidate(Employee employee, SessionRevocationReason reason) {
        employee.advanceAuthorizationVersion();
        employees.flush();
        sessions.revokeAllForEmployee(employee.getId(), reason);
    }

    private void requireEligibleSuperAdmin() {
        if (!access.eligibleSuperAdminExists()) throw conflict("At least one active, unlocked Super Admin is required.");
    }

    private Employee find(UUID id) { return employees.findById(id).orElseThrow(() -> notFound("Employee")); }
    private Employee lockEmployee(UUID id) { return employees.findForCredentialWrite(id).orElseThrow(() -> notFound("Employee")); }

    private void validate(Object input) {
        if (input == null || !validator.validate(input).isEmpty()) throw new IllegalArgumentException("Employee fields are invalid.");
    }

    private static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT, message); }
    private static ResponseStatusException notFound(String resource) { return new ResponseStatusException(HttpStatus.NOT_FOUND, resource + " not found."); }

    public record CreateEmployee(@NotBlank @Size(max = 32) String employeeCode,
                                 @NotBlank @Email @Pattern(regexp = "[^ @]+@[^ @]+[.][^ @]+") @Size(max = 254) String email,
                                 @NotBlank @Size(max = 100) String firstName, @Size(max = 100) String lastName,
                                 @Size(max = 32) String phone, @Size(max = 100) String designation) { }

    public record Profile(@NotBlank @Size(max = 100) String firstName, @Size(max = 100) String lastName,
                          @Size(max = 32) String phone, @Size(max = 100) String designation) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) {
            throw new IllegalArgumentException("Only profile fields may be updated.");
        }
    }

    public record EmployeeDetails(UUID id, String employeeCode, String email, String firstName, String lastName,
                                  String phone, String designation, EmployeeLifecycleStatus lifecycleStatus, boolean accountLocked) {
        static EmployeeDetails from(Employee employee) {
            return new EmployeeDetails(employee.getId(), employee.getEmployeeCode(), employee.getEmail(), employee.getFirstName(),
                    employee.getLastName(), employee.getPhone(), employee.getDesignation(), employee.getLifecycleStatus(), employee.isAccountLocked());
        }
    }

    public record EmployeePage(List<EmployeeDetails> items, int page, int size, long total) { }
}
