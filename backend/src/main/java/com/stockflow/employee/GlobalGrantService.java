package com.stockflow.employee;

import com.stockflow.auth.AuthenticationSessionService;
import com.stockflow.auth.RecruiterAccessPolicy;
import com.stockflow.auth.SessionRevocationReason;
import com.stockflow.platform.audit.BusinessAuditService;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static com.stockflow.employee.EmployeeAccessStore.Role;
import static com.stockflow.employee.EmployeeLifecycleStatus.ACTIVE;

/** Organization-wide grants are separate from warehouse assignments and always revoke live sessions. */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
class GlobalGrantService {
    private static final Duration REAUTH_WINDOW = Duration.ofMinutes(5);
    private final EmployeeAccessStore access;
    private final EmployeeRepository employees;
    private final AuthenticationSessionService sessions;
    private final AuthorizationService authorization;
    private final BusinessAuditService businessAudit;
    private final RecruiterAccessPolicy recruiterAccess;

    GlobalGrantService(EmployeeAccessStore access, EmployeeRepository employees,
                       AuthenticationSessionService sessions, AuthorizationService authorization,BusinessAuditService businessAudit,
                       RecruiterAccessPolicy recruiterAccess) {
        this.access=access; this.employees=employees; this.sessions=sessions; this.authorization=authorization; this.businessAudit=businessAudit;
        this.recruiterAccess=recruiterAccess;
    }

    UUID grant(Jwt principal, UUID targetId, Role role, String reason) {
        UUID actor=authorizeRecentSuperAdmin(principal);
        if (actor.equals(targetId)) throw denied();
        if (recruiterAccess.isConfiguredRecruiter(targetId)) throw conflict("The recruiter account cannot receive global role grants.");
        if (role==null || role==Role.SUPER_ADMIN || role==Role.WAREHOUSE_STAFF) throw new IllegalArgumentException("Role is not eligible for an organization-wide grant.");
        Employee target=employees.findForCredentialWrite(targetId).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Employee not found."));
        if(target.getLifecycleStatus()!=ACTIVE || target.isAccountLocked()) throw conflict("Only active, unlocked employees may receive global grants.");
        List<Role> warehouseRoles=access.activeRoles(targetId), globalRoles=access.activeGlobalRoles(targetId);
        boolean hasAuditor=warehouseRoles.contains(Role.AUDITOR) || globalRoles.contains(Role.AUDITOR);
        boolean hasOther=warehouseRoles.stream().anyMatch(existing->existing!=Role.AUDITOR)
                || globalRoles.stream().anyMatch(existing->existing!=Role.AUDITOR);
        if ((role==Role.AUDITOR && hasOther) || (role!=Role.AUDITOR && hasAuditor))
            throw conflict("Auditor access cannot be combined with other roles.");
        if(access.hasGlobalGrant(targetId,role)) throw conflict("An active global grant already exists.");
        UUID id=access.grantGlobalRole(targetId,role,actor,reason(reason));
        invalidate(target);
        businessAudit.recordGlobalGrantChange(actor,targetId,id,role.name(),"GRANTED",reason(reason));
        return id;
    }

    void revoke(Jwt principal, UUID targetId, UUID grantId, String reason) {
        UUID actor=authorizeRecentSuperAdmin(principal);
        if(actor.equals(targetId)) throw denied();
        Employee target=employees.findForCredentialWrite(targetId).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Employee not found."));
        if(access.revokeGlobalRole(targetId,grantId,actor,reason(reason))!=1) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Active global grant not found.");
        invalidate(target);
        String role=access.globalGrantHistory(targetId).stream().filter(grant->grant.id().equals(grantId)).findFirst().orElseThrow().role().name();
        businessAudit.recordGlobalGrantChange(actor,targetId,grantId,role,"REVOKED",reason(reason));
    }

    List<EmployeeAccessStore.GlobalGrant> history(Jwt principal, UUID targetId) {
        authorizeRecentSuperAdmin(principal);
        if(!employees.existsById(targetId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Employee not found.");
        return access.globalGrantHistory(targetId);
    }

    private UUID authorizeRecentSuperAdmin(Jwt principal) {
        access.lockAdministration();
        UUID actor=authorization.requireSuperAdminGlobal(principal);
        Long version=principal.getClaim("authorization_version");
        UUID sid=UUID.fromString(principal.getClaimAsString("sid"));
        if(version==null || !sessions.isRecentlyAuthenticated(sid,actor,version,REAUTH_WINDOW))
            throw new AccessDeniedException("Recent reauthentication is required for global grant administration.");
        return actor;
    }

    private void invalidate(Employee employee) {
        employee.advanceAuthorizationVersion();
        employees.flush();
        sessions.revokeAllForEmployee(employee.getId(), SessionRevocationReason.AUTHORIZATION_CHANGED);
    }

    private static String reason(String value) {
        if(value==null || value.isBlank() || value.strip().length()>1000) throw new IllegalArgumentException("A reason up to 1000 characters is required.");
        return value.strip();
    }
    private static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT,message); }
    private static AccessDeniedException denied() { return new AccessDeniedException("Global grant administration is forbidden."); }
}
