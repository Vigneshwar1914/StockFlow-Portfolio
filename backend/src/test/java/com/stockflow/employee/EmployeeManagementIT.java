package com.stockflow.employee;

import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.ByteBuffer;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class EmployeeManagementIT {
    private static final UUID RECRUITER_ID = UUID.randomUUID();
    private static final UUID RECRUITER_WAREHOUSE_ONE = UUID.randomUUID();
    private static final UUID RECRUITER_WAREHOUSE_TWO = UUID.randomUUID();
    @Autowired EmployeeManagementService employees;
    @Autowired GlobalGrantService globalGrants;
    @Autowired AuthorizationService authorization;
    @Autowired com.stockflow.auth.AuthenticationSessionService authenticationSessions;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired org.springframework.web.context.WebApplicationContext web;
    @Autowired org.springframework.security.web.FilterChainProxy security;

    @DynamicPropertySource
    static void recruiterProperties(DynamicPropertyRegistry registry) {
        registry.add("stockflow.auth.recruiter.enabled", () -> "true");
        registry.add("stockflow.auth.recruiter.employee-id", RECRUITER_ID::toString);
        registry.add("stockflow.auth.recruiter.warehouse-ids", () -> RECRUITER_WAREHOUSE_ONE + "," + RECRUITER_WAREHOUSE_TWO);
    }

    @Test
    void employeeControllerRemainsBehindDefaultDeny() throws Exception {
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(web)
                .addFilters(security).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/employees"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/auth/reauthenticate")
                        .contentType("application/json").content("{}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/auth/email-change")
                        .contentType("application/json").content("{}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
    }

    @Test
    void reusableAuthorizationEnforcesWarehouseScopeGlobalBoundaryAndAuditorReadOnly() {
        rollback(() -> {
            Jwt operator=principal(false);
            UUID employee=UUID.fromString(operator.getSubject());
            UUID first=warehouse(); UUID second=warehouse();
            UUID assignment=UUID.randomUUID();
            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES (?,?,?)",bytes(assignment),bytes(employee),bytes(first));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES (?,?,'WAREHOUSE_STAFF',?,?)",
                    bytes(UUID.randomUUID()),bytes(employee),bytes(assignment),bytes(first));
            authorization.require(operator,EmployeeAccessStore.Role.WAREHOUSE_STAFF,AuthorizationService.Action.READ,first);
            assertThatThrownBy(()->authorization.require(operator,EmployeeAccessStore.Role.WAREHOUSE_STAFF,AuthorizationService.Action.READ,second))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(()->authorization.require(operator,EmployeeAccessStore.Role.WAREHOUSE_STAFF,AuthorizationService.Action.GLOBAL_CATALOGUE,null))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            Jwt auditor=principal(false);
            UUID auditEmployee=UUID.fromString(auditor.getSubject());
            UUID auditWarehouse=warehouse();
            UUID auditAssignment=UUID.randomUUID();
            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES (?,?,?)",bytes(auditAssignment),bytes(auditEmployee),bytes(auditWarehouse));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES (?,?,'AUDITOR',?,?)",
                    bytes(UUID.randomUUID()),bytes(auditEmployee),bytes(auditAssignment),bytes(auditWarehouse));
            authorization.require(auditor,EmployeeAccessStore.Role.AUDITOR,AuthorizationService.Action.READ,auditWarehouse);
            assertThatThrownBy(()->authorization.require(auditor,EmployeeAccessStore.Role.AUDITOR,AuthorizationService.Action.WRITE,auditWarehouse))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            Jwt admin=principal(true);
            authorization.require(admin,EmployeeAccessStore.Role.SUPER_ADMIN,AuthorizationService.Action.GLOBAL_CATALOGUE,null);
        });
    }

    private UUID warehouse(){
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES (?,?,?)",bytes(id),"WH-"+id.toString().substring(0,8).toUpperCase(java.util.Locale.ROOT),"Authorization warehouse");
        return id;
    }

    @Test
    void duplicateEmailAndDuplicateCodeEachFailWithConflict() {
        for (boolean duplicateEmail : java.util.List.of(true, false)) {
            rollback(() -> {
                Jwt admin = principal(true);
                String suffix = UUID.randomUUID().toString().substring(0, 8);
                String code = "SF-" + suffix;
                String email = suffix + "@stockflow.test";
                employees.create(admin, new EmployeeManagementService.CreateEmployee(code, email, "Ada", null, null, null));
                var duplicate = new EmployeeManagementService.CreateEmployee(duplicateEmail ? code + "-NEW" : code,
                        duplicateEmail ? email : "new-" + email, "Grace", null, null, null);
                assertThatThrownBy(() -> employees.create(admin, duplicate))
                        .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                                failure -> assertThat(failure.getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT));
            });
        }
    }

    @Test
    void creationProfileAndSearchPreserveIdentity() {
        rollback(() -> {
            Jwt admin = principal(true);
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            var input = new EmployeeManagementService.CreateEmployee(" sf-" + suffix + " ",
                    " PERSON-" + suffix + "@stockflow.test ", " Ada ", null, null, null);
            var created = employees.create(admin, input);
            assertThat(created.employeeCode()).isEqualTo(("SF-" + suffix).toUpperCase(java.util.Locale.ROOT));
            assertThat(created.email()).isEqualTo("person-" + suffix + "@stockflow.test");
            assertThat(created.lifecycleStatus()).isEqualTo(EmployeeLifecycleStatus.PENDING_ACTIVATION);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_credentials WHERE employee_id = ?",
                    Integer.class, bytes(created.id()))).isZero();
            var updated = employees.update(admin, created.id(), new EmployeeManagementService.Profile("Grace", "Hopper", null, "Engineer"));
            assertThat(updated.employeeCode()).isEqualTo(created.employeeCode());
            assertThat(updated.email()).isEqualTo(created.email());
            assertThat(employees.list(admin, suffix, EmployeeLifecycleStatus.PENDING_ACTIVATION, null, null, 0, 1)
                    .items()).containsExactly(updated);
            assertThat(employees.list(admin, suffix, EmployeeLifecycleStatus.PENDING_ACTIVATION, null, null, 1, 1)
                    .items()).isEmpty();
            assertThatThrownBy(() -> employees.create(admin, new EmployeeManagementService.CreateEmployee(
                    "INVALID", "not-an-email", "", null, null, null))).isInstanceOf(IllegalArgumentException.class);
        });
    }

    @Test
    void warehouseScopeAuditorExclusivityAndDeactivationPreserveHistory() {
        rollback(() -> {
            Jwt admin = principal(true);
            Jwt target = principal(false);
            UUID employee = UUID.fromString(target.getSubject());
            UUID session = UUID.fromString(target.getClaimAsString("sid"));
            UUID warehouse = UUID.randomUUID();
            jdbc.update("INSERT INTO warehouses(id, warehouse_code, name) VALUES (?,?,?)", bytes(warehouse),
                    "WH-" + warehouse.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT), "Review warehouse");
            assertThatThrownBy(() -> employees.grantRole(admin, employee, EmployeeAccessStore.Role.AUDITOR, warehouse))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
            employees.grantWarehouse(admin, employee, warehouse);
            employees.grantRole(admin, employee, EmployeeAccessStore.Role.AUDITOR, warehouse);
            assertThatThrownBy(() -> employees.grantRole(admin, employee, EmployeeAccessStore.Role.SUPER_ADMIN, null))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
            assertThat(employees.list(admin, null, EmployeeLifecycleStatus.ACTIVE, EmployeeAccessStore.Role.AUDITOR, warehouse, 0, 25)
                    .items()).extracting(EmployeeManagementService.EmployeeDetails::id).containsExactly(employee);
            assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM authentication_sessions WHERE id = ?",
                    Boolean.class, bytes(session))).isTrue();
            UUID recentSession = insertSession(employee, 2);
            employees.deactivate(admin, employee);
            assertThat(employees.details(admin, employee).lifecycleStatus()).isEqualTo(EmployeeLifecycleStatus.DEACTIVATED);
            assertThat(employees.history(admin, employee)).hasSize(2).allMatch(row -> row.revokedAt() != null);
            assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM authentication_sessions WHERE id = ?",
                    Boolean.class, bytes(recentSession))).isTrue();
            employees.reactivate(admin, employee);
            assertThat(employees.details(admin, employee).lifecycleStatus()).isEqualTo(EmployeeLifecycleStatus.PENDING_ACTIVATION);
            assertThat(employees.history(admin, employee)).hasSize(2).allMatch(row -> row.revokedAt() != null);
        });
    }

    @Test
    void organizationWideGrantAndAdministrativeLockRemainIndependentOfLifecycle() {
        rollback(() -> {
            Jwt admin = principal(true);
            Jwt target = principal(false);
            UUID id = UUID.fromString(target.getSubject());
            UUID assignment = employees.grantRole(admin, id, EmployeeAccessStore.Role.SUPER_ADMIN, null);
            assertThat(employees.history(admin, id)).singleElement().satisfies(row -> {
                assertThat(row.role()).isEqualTo("SUPER_ADMIN");
                assertThat(row.warehouseId()).isNull();
            });
            employees.setLocked(admin, id, true);
            var locked = employees.details(admin, id);
            assertThat(locked.accountLocked()).isTrue();
            assertThat(locked.lifecycleStatus()).isEqualTo(EmployeeLifecycleStatus.ACTIVE);
            employees.revokeRole(admin, id, assignment);
            assertThat(employees.history(admin, id)).singleElement().satisfies(row -> assertThat(row.revokedAt()).isNotNull());
        });
    }

    @Test
    void deactivationRevokesGlobalGrantsAtomicallyAndReactivationDoesNotRestoreThem() {
        rollback(() -> {
            Jwt admin=principal(true), target=principal(false);
            UUID targetId=UUID.fromString(target.getSubject()), session=UUID.fromString(target.getClaimAsString("sid"));
            UUID grant=UUID.randomUUID();
            jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,'PROCUREMENT_MANAGER',?)",
                    bytes(grant),bytes(targetId),bytes(UUID.fromString(admin.getSubject())));

            employees.deactivate(admin,targetId);
            assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM employee_global_grants WHERE id=?",Boolean.class,bytes(grant))).isTrue();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM global_grant_audit WHERE grant_id=? AND action='REVOKED' AND reason='EMPLOYEE_DEACTIVATED'",Integer.class,bytes(grant))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM authentication_sessions WHERE id=?",Boolean.class,bytes(session))).isTrue();

            employees.reactivate(admin,targetId);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_global_grants WHERE employee_id=? AND active_marker=1",Integer.class,bytes(targetId))).isZero();
        });
    }

    @Test
    void auditorExclusivityIncludesGlobalAndWarehouseRolesInBothDirections() {
        rollback(() -> {
            Jwt admin = principal(true);
            Jwt operationalTarget = principal(false);
            UUID operationalId = UUID.fromString(operationalTarget.getSubject());
            UUID operationalWarehouse = warehouse();
            employees.grantWarehouse(admin, operationalId, operationalWarehouse);
            jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,'PROCUREMENT_MANAGER',?)",
                    bytes(UUID.randomUUID()), bytes(operationalId), bytes(UUID.fromString(admin.getSubject())));

            assertThatThrownBy(() -> employees.grantRole(admin, operationalId, EmployeeAccessStore.Role.AUDITOR, operationalWarehouse))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);

            Jwt auditorTarget = principal(false);
            UUID auditorId = UUID.fromString(auditorTarget.getSubject());
            UUID auditorWarehouse = warehouse();
            jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,'AUDITOR',?)",
                    bytes(UUID.randomUUID()), bytes(auditorId), bytes(UUID.fromString(admin.getSubject())));
            employees.grantWarehouse(admin, auditorId, auditorWarehouse);

            assertThatThrownBy(() -> employees.grantRole(admin, auditorId, EmployeeAccessStore.Role.INVENTORY_MANAGER, auditorWarehouse))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        });
    }

    @Test
    void recruiterCannotReceiveAdditionalWarehouseRolesWarehousesOrGlobalGrants() {
        rollback(() -> {
            UUID adminId;
            Jwt admin = principal(true);
            adminId = UUID.fromString(admin.getSubject());
            jdbc.update("UPDATE authentication_sessions SET last_reauthenticated_at=CURRENT_TIMESTAMP(6) WHERE id=?",
                    bytes(UUID.fromString(admin.getClaimAsString("sid"))));
            jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,'Synthetic recruiter','ACTIVE')",
                    bytes(RECRUITER_ID), "SF-REC-" + RECRUITER_ID.toString().substring(0, 8).toUpperCase(),
                    RECRUITER_ID + "@stockflow.test");
            insertWarehouse(RECRUITER_WAREHOUSE_ONE, "REC1");
            insertWarehouse(RECRUITER_WAREHOUSE_TWO, "REC2");
            UUID unexpectedWarehouse = warehouse();
            assignRecruiterAuditor(RECRUITER_WAREHOUSE_ONE, adminId);
            assignRecruiterAuditor(RECRUITER_WAREHOUSE_TWO, adminId);

            assertThatThrownBy(() -> employees.grantWarehouse(admin, RECRUITER_ID, unexpectedWarehouse))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                    .hasMessageContaining("configured synthetic warehouses");
            assertThatThrownBy(() -> employees.grantRole(admin, RECRUITER_ID,
                    EmployeeAccessStore.Role.INVENTORY_MANAGER, RECRUITER_WAREHOUSE_ONE))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                    .hasMessageContaining("configured warehouse Auditor");
            assertThatThrownBy(() -> globalGrants.grant(admin, RECRUITER_ID, EmployeeAccessStore.Role.AUDITOR,
                    "Synthetic recruiter restriction test"))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                    .hasMessageContaining("cannot receive global role grants");
        });
    }

    @Test
    void expiredRevokedRecruiterSessionAndRefreshHistoryAreRemovedByBoundedCleanup() {
        rollback(() -> {
            jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) "
                            + "VALUES(?,?,?,'Synthetic recruiter','ACTIVE')",
                    bytes(RECRUITER_ID), "SF-REC-CLEANUP-" + RECRUITER_ID.toString().substring(0, 8).toUpperCase(),
                    RECRUITER_ID + "@stockflow.test");
            UUID session = UUID.randomUUID();
            jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,created_at,"
                            + "last_activity_at,absolute_expires_at,revoked_at,revoke_reason) "
                            + "VALUES(?,?,0,'1970-01-01 00:00:01','1970-01-01 00:00:01','1970-01-01 00:00:02',"
                            + "'1970-01-01 00:00:01','USER_LOGOUT')",
                    bytes(session), bytes(RECRUITER_ID));
            jdbc.update("INSERT INTO refresh_tokens(id,session_id,token_hash,created_at,expires_at) "
                            + "VALUES(?,?,?,'1970-01-01 00:00:01','1970-01-01 00:00:02')",
                    bytes(UUID.randomUUID()), bytes(session), new byte[32]);

            authenticationSessions.purgeExpiredBatch();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM authentication_sessions WHERE id=?",
                    Integer.class, bytes(session))).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_tokens WHERE session_id=?",
                    Integer.class, bytes(session))).isZero();
        });
    }

    private void insertWarehouse(UUID id, String suffix) {
        jdbc.update("INSERT INTO warehouses(id,warehouse_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",
                bytes(id), "SF-" + suffix + "-" + id.toString().substring(0, 6).toUpperCase(), "Synthetic recruiter warehouse " + suffix);
    }

    private void assignRecruiterAuditor(UUID warehouse, UUID assignedBy) {
        UUID assignment = UUID.randomUUID();
        jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id,assigned_by) VALUES(?,?,?,?)",
                bytes(assignment), bytes(RECRUITER_ID), bytes(warehouse), bytes(assignedBy));
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id,assigned_by) "
                        + "VALUES(?,?,'AUDITOR',?,?,?)",
                bytes(UUID.randomUUID()), bytes(RECRUITER_ID), bytes(assignment), bytes(warehouse), bytes(assignedBy));
    }

    @Test
    void competingAdministratorsCannotDeactivateEachOther() throws Exception {
        var transaction = new TransactionTemplate(transactions);
        var pair = transaction.execute(status -> java.util.List.of(principal(true), principal(true)));
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            var first = pool.submit(() -> deactivateAtBarrier(barrier, pair.get(0), pair.get(1)));
            var second = pool.submit(() -> deactivateAtBarrier(barrier, pair.get(1), pair.get(0)));
            assertThat(java.util.List.of(first.get(30, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(30, java.util.concurrent.TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        }
    }

    private boolean deactivateAtBarrier(java.util.concurrent.CyclicBarrier barrier, Jwt actor, Jwt target) throws Exception {
        barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
        try {
            employees.deactivate(actor, UUID.fromString(target.getSubject()));
            return true;
        } catch (org.springframework.security.access.AccessDeniedException rejected) {
            return false;
        }
    }

    @Test
    void callerRollbackRestoresLifecycleAssignmentsAndSessionTogether() {
        var transaction = new TransactionTemplate(transactions);
        var pair = transaction.execute(status -> java.util.List.of(principal(true), principal(false)));
        Jwt admin = pair.get(0);
        UUID target = UUID.fromString(pair.get(1).getSubject());
        UUID session = UUID.fromString(pair.get(1).getClaimAsString("sid"));
        UUID warehouse = UUID.randomUUID();
        transaction.executeWithoutResult(status -> {
            jdbc.update("INSERT INTO warehouses(id, warehouse_code, name) VALUES (?,?,?)", bytes(warehouse),
                    "WH-" + warehouse.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT), "Rollback warehouse");
            jdbc.update("INSERT INTO employee_warehouse_assignments(id, employee_id, warehouse_id) VALUES (?,?,?)",
                    bytes(UUID.randomUUID()), bytes(target), bytes(warehouse));
        });
        rollback(() -> employees.deactivate(admin, target));
        assertThat(employees.details(admin, target).lifecycleStatus()).isEqualTo(EmployeeLifecycleStatus.ACTIVE);
        assertThat(employees.history(admin, target)).singleElement().satisfies(row -> assertThat(row.revokedAt()).isNull());
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NULL FROM authentication_sessions WHERE id = ?",
                Boolean.class, bytes(session))).isTrue();
        assertThat(jdbc.queryForObject("SELECT authorization_version FROM employees WHERE id = ?", Long.class, bytes(target))).isZero();
    }

    @Test
    void revokedAdministratorCannotReadThroughAnOlderTransactionSnapshot() {
        var transaction = new TransactionTemplate(transactions);
        var pair = transaction.execute(status -> java.util.List.of(principal(true), principal(true)));
        var actor = pair.getFirst();
        UUID actorId = UUID.fromString(actor.getSubject());
        try (var pool = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(status -> {
                assertThat(jdbc.queryForObject("SELECT lifecycle_status FROM employees WHERE id = ?", String.class,
                        bytes(actorId))).isEqualTo("ACTIVE");
                var deactivation = pool.submit(() -> employees.deactivate(pair.get(1), actorId));
                org.assertj.core.api.Assertions.assertThatCode(() -> deactivation.get(20, java.util.concurrent.TimeUnit.SECONDS))
                        .doesNotThrowAnyException();
                assertThatThrownBy(() -> employees.details(actor, actorId))
                        .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
                status.setRollbackOnly();
            });
        }
    }

    @Test
    void revokedAdministratorCannotWriteThroughAnOlderTransactionSnapshot() {
        var transaction = new TransactionTemplate(transactions);
        var pair = transaction.execute(status -> java.util.List.of(principal(true), principal(true)));
        var actor = pair.get(0);
        UUID actorId = UUID.fromString(actor.getSubject());
        try (var pool = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(status -> {
                assertThat(jdbc.queryForObject("SELECT lifecycle_status FROM employees WHERE id = ?", String.class,
                        bytes(actorId))).isEqualTo("ACTIVE");
                var deactivation = pool.submit(() -> employees.deactivate(pair.get(1), actorId));
                org.assertj.core.api.Assertions.assertThatCode(() -> deactivation.get(20, java.util.concurrent.TimeUnit.SECONDS))
                        .doesNotThrowAnyException();
                assertThatThrownBy(() -> employees.create(actor, new EmployeeManagementService.CreateEmployee(
                        "SF-STALE-" + UUID.randomUUID().toString().substring(0, 8), UUID.randomUUID() + "@stockflow.test",
                        "Stale", null, null, null))).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
                status.setRollbackOnly();
            });
        }
    }

    @Test
    void profileContractRejectsIdentityChangesAndResponseContainsNoCredentials() throws Exception {
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        assertThatThrownBy(() -> mapper.readValue("{\"firstName\":\"Ada\",\"email\":\"other@stockflow.test\"}",
                EmployeeManagementService.Profile.class)).isInstanceOf(tools.jackson.core.JacksonException.class);
        rollback(() -> {
            Jwt admin = principal(true);
            var detail = employees.details(admin, UUID.fromString(admin.getSubject()));
            assertThat(mapper.valueToTree(detail).propertyNames()).containsExactlyInAnyOrder("id", "employeeCode", "email",
                    "firstName", "lastName", "phone", "designation", "lifecycleStatus", "accountLocked");
        });
    }

    @Test
    void serviceRejectsNonAdministratorsAndSelfDirectedAccessChanges() {
        rollback(() -> {
            Jwt ordinary = principal(false);
            assertThatThrownBy(() -> employees.list(ordinary, null, null, null, null, 0, 25))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            Jwt admin = principal(true);
            assertThatThrownBy(() -> employees.deactivate(admin, UUID.fromString(admin.getSubject())))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        });
    }

    private void rollback(Runnable work) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            work.run();
            status.setRollbackOnly();
        });
    }

    private Jwt principal(boolean admin) {
        UUID id = UUID.randomUUID();
        String code = "SF-" + id.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id, employee_code, email, first_name, lifecycle_status) VALUES (?,?,?,?, 'ACTIVE')",
                bytes(id), code, id + "@stockflow.test", "Test");
        if (admin) {
            jdbc.update("INSERT INTO employee_role_assignments(id, employee_id, role_code) VALUES (?, ?, 'SUPER_ADMIN')",
                    bytes(UUID.randomUUID()), bytes(id));
        }
        UUID session = insertSession(id, 0);
        return Jwt.withTokenValue("test-principal").header("alg", "RS256").subject(id.toString())
                .claim("sid", session.toString()).claim("authorization_version", 0L).build();
    }

    private UUID insertSession(UUID employee, long version) {
        UUID session = UUID.randomUUID();
        jdbc.update("INSERT INTO authentication_sessions(id, employee_id, authorization_version, absolute_expires_at) "
                + "VALUES (?,?,?,CURRENT_TIMESTAMP + INTERVAL 8 HOUR)", bytes(session), bytes(employee), version);
        return session;
    }

    private static byte[] bytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }
}
