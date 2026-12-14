package com.stockflow.employee;

import com.stockflow.auth.AuthenticationSessionService;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;
import java.util.Set;
import java.util.EnumSet;

/** Shared role and scope checks for business services. Call from inside the command/read transaction. */
@Service
public class AuthorizationService {
    public enum Action { READ, WRITE, GLOBAL_CATALOGUE }
    public enum GlobalCapability {
        CATEGORY_MANAGE, PRODUCT_MANAGE, BARCODE_CONVERSION_MANAGE, SELLING_PRICE_READ,
        SELLING_PRICE_MANAGE, PURCHASE_COST_READ, PURCHASE_COST_MANAGE, SUPPLIER_MANAGE,
        CATALOGUE_READ, COMMERCIAL_READ, CUSTOMER_MANAGE
    }
    private final EmployeeRepository employees;
    private final EmployeeAccessStore access;
    private final AuthenticationSessionService sessions;

    AuthorizationService(EmployeeRepository employees, EmployeeAccessStore access, AuthenticationSessionService sessions) {
        this.employees=employees;
        this.access=access;
        this.sessions=sessions;
    }

    @Transactional
    public void require(Jwt principal, EmployeeAccessStore.Role role, Action action, UUID warehouseId) {
        UUID actor=employeeId(principal);
        Long version;
        UUID session;
        try { version=principal.getClaim("authorization_version"); session=UUID.fromString(principal.getClaimAsString("sid")); }
        catch(RuntimeException malformed) { throw denied(); }
        Employee employee=employees.findById(actor).orElseThrow(AuthorizationService::denied);
        if(version==null || !sessions.isCurrent(session,actor,version) || employee.getLifecycleStatus()!=EmployeeLifecycleStatus.ACTIVE
                || employee.isAccountLocked()) throw denied();
        if(role==EmployeeAccessStore.Role.SUPER_ADMIN) {
            if(warehouseId!=null || !access.hasRole(actor,role,null)) throw denied();
            return;
        }
        if(action==Action.GLOBAL_CATALOGUE || warehouseId==null
                || (role==EmployeeAccessStore.Role.AUDITOR && action!=Action.READ)
                || !access.hasRole(actor,role,warehouseId)
                || access.activeWarehouseAssignment(actor,warehouseId)==null) throw denied();
    }

    /** Rechecks that a verified principal still belongs to an active employee and live session. */
    @Transactional(readOnly = true)
    public void requireActiveEmployee(Jwt principal) {
        UUID actor = employeeId(principal);
        Long version;
        UUID session;
        try {
            version = principal.getClaim("authorization_version");
            session = UUID.fromString(principal.getClaimAsString("sid"));
        } catch (RuntimeException malformed) {
            throw denied();
        }
        Employee employee = employees.findById(actor).orElseThrow(AuthorizationService::denied);
        if (version == null || !sessions.isCurrent(session, actor, version)
                || employee.getLifecycleStatus() != EmployeeLifecycleStatus.ACTIVE || employee.isAccountLocked()) {
            throw denied();
        }
    }

    /** Requires a live organization-wide Super Admin and returns its verified employee ID. */
    @Transactional
    public UUID requireGlobalCatalogueManager(Jwt principal) {
        return requireCapability(principal, GlobalCapability.PRODUCT_MANAGE);
    }

    @Transactional
    public UUID requireSuperAdminGlobal(Jwt principal) {
        UUID actor=liveGlobalActor(principal);
        if(!access.hasRole(actor,EmployeeAccessStore.Role.SUPER_ADMIN,null)) throw denied();
        return actor;
    }

    /** Warehouse detail reads are limited to an explicit active role assignment at that warehouse. */
    @Transactional
    public UUID requireWarehouseRead(Jwt principal, UUID warehouseId) {
        UUID actor=liveGlobalActor(principal);
        if(access.hasRole(actor,EmployeeAccessStore.Role.SUPER_ADMIN,null)) return actor;
        if(warehouseId==null || access.activeWarehouseAssignment(actor,warehouseId)==null
                || !access.hasWarehouseReadRole(actor,warehouseId)) throw denied();
        return actor;
    }

    /** Live-session and resource-scope probe for services that intentionally hide out-of-scope resources. */
    @Transactional
    public boolean canReadWarehouse(Jwt principal, UUID warehouseId) {
        UUID actor=liveGlobalActor(principal);
        if(access.hasRole(actor,EmployeeAccessStore.Role.SUPER_ADMIN,null)) return true;
        return warehouseId!=null && access.activeWarehouseAssignment(actor,warehouseId)!=null
                && access.hasWarehouseReadRole(actor,warehouseId);
    }

    /** Requires a live inventory-manager role assignment scoped to the requested warehouse. */
    @Transactional
    public UUID requireWarehouseInventoryManagerWrite(Jwt principal, UUID warehouseId) {
        require(principal, EmployeeAccessStore.Role.INVENTORY_MANAGER, Action.WRITE, warehouseId);
        return employeeId(principal);
    }

    /** Non-throwing role probe that still validates and locks the current employee and session. */
    @Transactional
    public boolean hasSuperAdminGlobal(Jwt principal) {
        UUID actor=liveGlobalActor(principal);
        return access.hasRole(actor,EmployeeAccessStore.Role.SUPER_ADMIN,null);
    }

    /** Live-session organization capability check; Super Admin is the only implicit global grant. */
    @Transactional
    public UUID requireCapability(Jwt principal, GlobalCapability capability) {
        UUID actor=liveGlobalActor(principal);
        if (access.hasRole(actor, EmployeeAccessStore.Role.SUPER_ADMIN, null)) return actor;
        if (!hasCapability(actor,capability)) throw denied();
        return actor;
    }

    /** Non-throwing capability probe; unlike catching AccessDeniedException it preserves the caller transaction. */
    @Transactional
    public boolean hasCapability(Jwt principal,GlobalCapability capability) {
        UUID actor=liveGlobalActor(principal);
        return hasRoleCapability(actor,capability);
    }

    /** Effective global capabilities for the live caller, derived through the same policy as protected services. */
    @Transactional
    public Set<GlobalCapability> effectiveGlobalCapabilities(Jwt principal) {
        UUID actor=liveGlobalActor(principal);
        EnumSet<GlobalCapability> effective=EnumSet.noneOf(GlobalCapability.class);
        for(GlobalCapability capability:GlobalCapability.values()) {
            if(hasRoleCapability(actor,capability)) effective.add(capability);
        }
        return Set.copyOf(effective);
    }

    private boolean hasRoleCapability(UUID actor,GlobalCapability capability) {
        if(access.hasRole(actor,EmployeeAccessStore.Role.SUPER_ADMIN,null)) return true;
        return hasCapability(actor,capability);
    }

    private boolean hasCapability(UUID actor,GlobalCapability capability) {
        return switch (capability) {
            case CATEGORY_MANAGE -> access.hasGlobalCapability(actor,"CATEGORY_MANAGE");
            case PRODUCT_MANAGE -> access.hasGlobalCapability(actor,"PRODUCT_MANAGE");
            case BARCODE_CONVERSION_MANAGE -> access.hasGlobalCapability(actor,"BARCODE_CONVERSION_MANAGE");
            case SELLING_PRICE_READ -> access.hasGlobalCapability(actor,"SELLING_PRICE_READ")
                    || access.hasGlobalCapability(actor,"SELLING_PRICE_MANAGE");
            case SELLING_PRICE_MANAGE -> access.hasGlobalCapability(actor,"SELLING_PRICE_MANAGE");
            case PURCHASE_COST_READ -> access.hasGlobalCapability(actor,"PURCHASE_COST_READ")
                    || access.hasGlobalCapability(actor,"PURCHASE_COST_MANAGE");
            case PURCHASE_COST_MANAGE -> access.hasGlobalCapability(actor,"PURCHASE_COST_MANAGE");
            case SUPPLIER_MANAGE -> access.hasGlobalCapability(actor,"SUPPLIER_MANAGE");
            case CATALOGUE_READ -> access.hasGlobalCapability(actor,"CATALOGUE_READ");
            case COMMERCIAL_READ -> access.hasGlobalCapability(actor,"COMMERCIAL_READ");
            case CUSTOMER_MANAGE -> access.hasGlobalCapability(actor,"CUSTOMER_MANAGE");
        };
    }

    private UUID liveGlobalActor(Jwt principal) {
        // The global-role and session SELECT ... FOR UPDATE checks must join a read-write transaction.
        UUID actor=employeeId(principal); Long version; UUID session;
        try { version=principal.getClaim("authorization_version"); session=UUID.fromString(principal.getClaimAsString("sid")); }
        catch(RuntimeException malformed) { throw denied(); }
        access.lockAdministration();
        Employee employee=employees.findForCredentialWrite(actor).orElseThrow(AuthorizationService::denied);
        if(version==null || !sessions.isCurrentForUpdate(session,actor,version)
                || employee.getLifecycleStatus()!=EmployeeLifecycleStatus.ACTIVE || employee.isAccountLocked()) throw denied();
        return actor;
    }

    /** Returns the live global role context used in business audit rows for a checked capability. */
    @Transactional
    public String globalAuthorizationContext(Jwt principal, GlobalCapability capability) {
        UUID actor=requireCapability(principal,capability);
        if(access.hasRole(actor,EmployeeAccessStore.Role.SUPER_ADMIN,null)) return "SUPER_ADMIN:GLOBAL";
        String roles=access.activeGlobalRoles(actor).stream().map(Enum::name).sorted().collect(java.util.stream.Collectors.joining("+"));
        if(roles.isBlank()) throw denied();
        return "GLOBAL:"+roles;
    }

    private static UUID employeeId(Jwt principal) {
        try { return UUID.fromString(principal.getSubject()); }
        catch(RuntimeException malformed) { throw denied(); }
    }
    private static AccessDeniedException denied() { return new AccessDeniedException("The requested action is not authorized."); }
}
