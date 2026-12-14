package com.stockflow.employee;

import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.ByteBuffer;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers=TestDatabaseGuard.class)
class GlobalGrantIT {
    @Autowired GlobalGrantService grants;
    @Autowired AuthorizationService authorization;
    @Autowired CurrentEmployeeService currentEmployees;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    @Test void grantAndRevocationAreAuditedAndInvalidateTargetAuthorization() {
        new TransactionTemplate(transactions).executeWithoutResult(status->{
            try {
                Jwt admin=actor("SUPER_ADMIN",true);
                UUID target=employeeWithWarehouseRole("INVENTORY_MANAGER");
                UUID session=addSession(target,false);
                UUID id=grants.grant(admin,target,EmployeeAccessStore.Role.INVENTORY_MANAGER,"Global catalogue duties");
                assertThat(jdbc.queryForObject("SELECT authorization_version FROM employees WHERE id=?",Long.class,bytes(target))).isEqualTo(1L);
                assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM authentication_sessions WHERE id=?",Boolean.class,bytes(session))).isTrue();
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM global_grant_audit WHERE grant_id=? AND action='GRANTED'",Integer.class,bytes(id))).isEqualTo(1);
                grants.revoke(admin,target,id,"Role changed");
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM global_grant_audit WHERE grant_id=?",Integer.class,bytes(id))).isEqualTo(2);
                assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM employee_global_grants WHERE id=?",Boolean.class,bytes(id))).isTrue();
                assertThat(jdbc.queryForObject("SELECT authorization_version FROM employees WHERE id=?",Long.class,bytes(target))).isEqualTo(2L);
            } finally { status.setRollbackOnly(); }
        });
    }

    @Test void selfGrantAndAuditorCombinationAreRejected() {
        new TransactionTemplate(transactions).executeWithoutResult(status->{
            try {
                Jwt admin=actor("SUPER_ADMIN",true); UUID actor=UUID.fromString(admin.getSubject());
                assertThatThrownBy(()->grants.grant(admin,actor,EmployeeAccessStore.Role.PROCUREMENT_MANAGER,"Self grant"))
                        .isInstanceOf(AccessDeniedException.class);
                UUID target=employeeWithWarehouseRole("SALES_MANAGER");
                assertThatThrownBy(()->grants.grant(admin,target,EmployeeAccessStore.Role.AUDITOR,"Auditor role"))
                        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_global_grants WHERE employee_id=?",Integer.class,bytes(target))).isZero();
            } finally { status.setRollbackOnly(); }
        });
    }

    @Test void predefinedGlobalCapabilitiesRespectCommercialBoundaries() {
        new TransactionTemplate(transactions).executeWithoutResult(status->{
            try {
                Jwt inventory=globalActor("INVENTORY_MANAGER");
                Jwt procurement=globalActor("PROCUREMENT_MANAGER");
                Jwt sales=globalActor("SALES_MANAGER");
                Jwt auditor=globalActor("AUDITOR");
                assertThat(authorization.requireCapability(inventory,AuthorizationService.GlobalCapability.PRODUCT_MANAGE)).isEqualTo(UUID.fromString(inventory.getSubject()));
                assertThat(authorization.requireCapability(inventory,AuthorizationService.GlobalCapability.SELLING_PRICE_READ)).isEqualTo(UUID.fromString(inventory.getSubject()));
                assertThatThrownBy(()->authorization.requireCapability(inventory,AuthorizationService.GlobalCapability.PURCHASE_COST_READ)).isInstanceOf(AccessDeniedException.class);
                assertThat(authorization.requireCapability(procurement,AuthorizationService.GlobalCapability.SUPPLIER_MANAGE)).isEqualTo(UUID.fromString(procurement.getSubject()));
                assertThat(authorization.requireCapability(procurement,AuthorizationService.GlobalCapability.PURCHASE_COST_READ)).isEqualTo(UUID.fromString(procurement.getSubject()));
                assertThatThrownBy(()->authorization.requireCapability(procurement,AuthorizationService.GlobalCapability.SELLING_PRICE_READ)).isInstanceOf(AccessDeniedException.class);
                assertThat(authorization.requireCapability(sales,AuthorizationService.GlobalCapability.SELLING_PRICE_MANAGE)).isEqualTo(UUID.fromString(sales.getSubject()));
                assertThatThrownBy(()->authorization.requireCapability(sales,AuthorizationService.GlobalCapability.PURCHASE_COST_READ)).isInstanceOf(AccessDeniedException.class);
                assertThat(authorization.requireCapability(auditor,AuthorizationService.GlobalCapability.COMMERCIAL_READ)).isEqualTo(UUID.fromString(auditor.getSubject()));
                assertThatThrownBy(()->authorization.requireCapability(auditor,AuthorizationService.GlobalCapability.CATEGORY_MANAGE)).isInstanceOf(AccessDeniedException.class);
            } finally { status.setRollbackOnly(); }
        });
    }

    @Test void globalGrantAdministrationRequiresRecentReauthentication() {
        new TransactionTemplate(transactions).executeWithoutResult(status->{
            try {
                Jwt staleAdmin=actor("SUPER_ADMIN",false); UUID target=employeeWithWarehouseRole("SALES_MANAGER");
                assertThatThrownBy(()->grants.grant(staleAdmin,target,EmployeeAccessStore.Role.SALES_MANAGER,"Test grant"))
                        .isInstanceOf(AccessDeniedException.class);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_global_grants WHERE employee_id=?",Integer.class,bytes(target))).isZero();
            } finally { status.setRollbackOnly(); }
        });
    }

    @Test void compatibleGlobalRolesCombineOnlyTheirExplicitCapabilities() {
        new TransactionTemplate(transactions).executeWithoutResult(status->{
            try {
                Jwt admin=actor("SUPER_ADMIN",true);
                UUID target=employeeWithWarehouseRole("INVENTORY_MANAGER");
                grants.grant(admin,target,EmployeeAccessStore.Role.INVENTORY_MANAGER,"Catalogue management");
                grants.grant(admin,target,EmployeeAccessStore.Role.SALES_MANAGER,"Selling price authority");
                Jwt targetPrincipal=principalFor(target,true);

                assertThat(authorization.requireCapability(targetPrincipal,AuthorizationService.GlobalCapability.PRODUCT_MANAGE)).isEqualTo(target);
                assertThat(authorization.requireCapability(targetPrincipal,AuthorizationService.GlobalCapability.SELLING_PRICE_MANAGE)).isEqualTo(target);
                assertThatThrownBy(()->authorization.requireCapability(targetPrincipal,AuthorizationService.GlobalCapability.PURCHASE_COST_READ))
                        .isInstanceOf(AccessDeniedException.class);
                assertThatThrownBy(()->grants.grant(admin,target,EmployeeAccessStore.Role.AUDITOR,"Auditor authority"))
                        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_global_grants WHERE employee_id=? AND active_marker=1",Integer.class,bytes(target))).isEqualTo(2);
            } finally { status.setRollbackOnly(); }
        });
    }

    @Test void currentEmployeeReturnsOnlyEffectiveGlobalCapabilitiesForCaller() {
        new TransactionTemplate(transactions).executeWithoutResult(status->{
            try {
                var admin=currentEmployees.current(actor("SUPER_ADMIN",true));
                assertThat(admin.globalCapabilities()).contains(AuthorizationService.GlobalCapability.SUPPLIER_MANAGE,
                        AuthorizationService.GlobalCapability.COMMERCIAL_READ);

                Jwt procurement=globalActor("PROCUREMENT_MANAGER");
                var procurementView=currentEmployees.current(procurement);
                assertThat(procurementView.globalCapabilities()).contains(AuthorizationService.GlobalCapability.SUPPLIER_MANAGE,
                        AuthorizationService.GlobalCapability.PURCHASE_COST_READ);
                assertThat(procurementView.globalCapabilities()).doesNotContain(AuthorizationService.GlobalCapability.COMMERCIAL_READ);

                Jwt auditor=globalActor("AUDITOR");
                var auditorView=currentEmployees.current(auditor);
                assertThat(auditorView.globalCapabilities()).contains(AuthorizationService.GlobalCapability.COMMERCIAL_READ,
                        AuthorizationService.GlobalCapability.CATALOGUE_READ);
                assertThat(auditorView.globalCapabilities()).doesNotContain(AuthorizationService.GlobalCapability.SUPPLIER_MANAGE);

                UUID warehouseOnly=employeeWithWarehouseRole("PROCUREMENT_MANAGER");
                Jwt warehousePrincipal=principalFor(warehouseOnly,true);
                assertThat(currentEmployees.current(warehousePrincipal).globalCapabilities()).isEmpty();

                UUID ungranted=employeeWithWarehouseRole("NONE");
                assertThat(currentEmployees.current(principalFor(ungranted,true)).globalCapabilities()).isEmpty();
            } finally { status.setRollbackOnly(); }
        });
    }

    @Test void subsequentCurrentEmployeeSnapshotExcludesRevokedGlobalGrant() {
        new TransactionTemplate(transactions).executeWithoutResult(status->{
            try {
                Jwt admin=actor("SUPER_ADMIN",true);
                UUID target=employeeWithWarehouseRole("PROCUREMENT_MANAGER");
                UUID grant=grants.grant(admin,target,EmployeeAccessStore.Role.PROCUREMENT_MANAGER,"Supplier management");
                Jwt activePrincipal=principalFor(target,true);
                assertThat(currentEmployees.current(activePrincipal).globalCapabilities())
                        .contains(AuthorizationService.GlobalCapability.SUPPLIER_MANAGE);

                grants.revoke(admin,target,grant,"Access removed");
                assertThatThrownBy(()->currentEmployees.current(activePrincipal)).isInstanceOf(AccessDeniedException.class);
                Jwt refreshedPrincipal=principalFor(target,true);
                assertThat(currentEmployees.current(refreshedPrincipal).globalCapabilities()).isEmpty();
            } finally { status.setRollbackOnly(); }
        });
    }

    private Jwt actor(String role,boolean recent) {
        UUID id=employeeWithWarehouseRole(role);
        if(role.equals("SUPER_ADMIN")) jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",bytes(UUID.randomUUID()),bytes(id));
        UUID session=addSession(id,recent);
        return Jwt.withTokenValue("grant-test").header("alg","RS256").subject(id.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();
    }
    private Jwt principalFor(UUID id,boolean recent) {
        UUID session=addSession(id,recent);
        Long version=jdbc.queryForObject("SELECT authorization_version FROM employees WHERE id=?",Long.class,bytes(id));
        return Jwt.withTokenValue("global-combination-test").header("alg","RS256").subject(id.toString())
                .claim("sid",session.toString()).claim("authorization_version",version).build();
    }
    private Jwt globalActor(String role) {
        UUID id=employeeWithWarehouseRole(role.equals("AUDITOR")?"NONE":role);
        jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,?,?)",bytes(UUID.randomUUID()),bytes(id),role,bytes(id));
        UUID session=addSession(id,true);
        return Jwt.withTokenValue("global-capability-test").header("alg","RS256").subject(id.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();
    }
    private UUID employeeWithWarehouseRole(String role) {
        UUID id=UUID.randomUUID();String suffix=id.toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",bytes(id),"G-"+suffix,id+"@stockflow.test","Grant test");
        if(!role.equals("SUPER_ADMIN")&&!role.equals("NONE")) {
            UUID warehouse=UUID.randomUUID(),assignment=UUID.randomUUID();
            jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)",bytes(warehouse),"GW-"+suffix,"Grant warehouse");
            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",bytes(assignment),bytes(id),bytes(warehouse));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,?,?,?)",bytes(UUID.randomUUID()),bytes(id),role,bytes(assignment),bytes(warehouse));
        }
        return id;
    }
    private UUID addSession(UUID employee,boolean recent) {
        UUID id=UUID.randomUUID();
        Long version=jdbc.queryForObject("SELECT authorization_version FROM employees WHERE id=?",Long.class,bytes(employee));
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,created_at,last_activity_at,absolute_expires_at,last_reauthenticated_at) "
                        + "VALUES(?,?,?,CURRENT_TIMESTAMP(6)-INTERVAL 31 SECOND,CURRENT_TIMESTAMP(6)-INTERVAL 31 SECOND,"
                        + "CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,IF(?,CURRENT_TIMESTAMP(6)-INTERVAL 30 SECOND,NULL))",
                bytes(id),bytes(employee),version,recent);
        return id;
    }
    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
}
