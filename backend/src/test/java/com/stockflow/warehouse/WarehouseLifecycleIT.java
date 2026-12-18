package com.stockflow.warehouse;

import com.stockflow.platform.database.TestDatabaseGuard;
import com.stockflow.employee.EmployeeManagementService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers=TestDatabaseGuard.class)
class WarehouseLifecycleIT {
    @Autowired WarehouseService warehouses;
    @Autowired EmployeeManagementService employeeManagement;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired MockMvc mockMvc;
    @MockitoBean JwtDecoder jwtDecoder;

    @Test void warehouseApiRequiresAuthenticationAtTheHttpBoundary() throws Exception {
        mockMvc.perform(get("/api/warehouses")).andExpect(status().isUnauthorized());
    }

    @Test void authenticatedSuperAdminCanReachWarehouseApi() throws Exception {
        Fixture f=fixture();
        try {
            when(jwtDecoder.decode("warehouse-api-test")).thenReturn(f.admin());
            mockMvc.perform(get("/api/warehouses").header("Authorization","Bearer warehouse-api-test"))
                    .andExpect(status().isOk());
        } finally { cleanup(f); }
    }

    @Test void auditorWarehouseSearchReturnsOnlyAssignedWarehouseCodesAndNames() throws Exception {
        UUID employee=UUID.randomUUID(),session=UUID.randomUUID();
        String suffix=employee.toString().substring(0,8).toUpperCase(Locale.ROOT);
        UUID first=UUID.randomUUID(),second=UUID.randomUUID(),hidden=UUID.randomUUID();
        UUID firstAssignment=UUID.randomUUID(),secondAssignment=UUID.randomUUID();
        try {
            jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",bytes(employee),"AUD-"+suffix,employee+"@warehouse.test","Auditor");
            jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)",bytes(first),"HYD-"+suffix,"Hyderabad");
            jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)",bytes(second),"BLR-"+suffix,"Bengaluru");
            jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)",bytes(hidden),"HID-"+suffix,"Restricted warehouse");
            for (var scope : List.of(new Object[]{first,firstAssignment},new Object[]{second,secondAssignment})) {
                UUID warehouse=(UUID)scope[0],assignment=(UUID)scope[1];
                jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",bytes(assignment),bytes(employee),bytes(warehouse));
                jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,'AUDITOR',?,?)",bytes(UUID.randomUUID()),bytes(employee),bytes(assignment),bytes(warehouse));
            }
            jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR,CURRENT_TIMESTAMP(6))",bytes(session),bytes(employee));
            Jwt auditor=Jwt.withTokenValue("warehouse-auditor-test").header("alg","RS256").subject(employee.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();
            when(jwtDecoder.decode("warehouse-auditor-test")).thenReturn(auditor);
            mockMvc.perform(get("/api/warehouses?page=0&size=100").header("Authorization","Bearer warehouse-auditor-test"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2))
                    .andExpect(jsonPath("$.content[0].warehouseCode").value("BLR-"+suffix))
                    .andExpect(jsonPath("$.content[0].name").value("Bengaluru"))
                    .andExpect(jsonPath("$.content[1].warehouseCode").value("HYD-"+suffix))
                    .andExpect(jsonPath("$.content[1].name").value("Hyderabad"));
        } finally {
            jdbc.update("DELETE FROM authentication_sessions WHERE id=?",bytes(session));
            jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id=?",bytes(employee));
            jdbc.update("DELETE FROM employee_warehouse_assignments WHERE employee_id=?",bytes(employee));
            jdbc.update("DELETE FROM warehouses WHERE id IN (?,?,?)",bytes(first),bytes(second),bytes(hidden));
            jdbc.update("DELETE FROM employees WHERE id=?",bytes(employee));
        }
    }

    @Test void legacyAssignedEmployeeCanReadDraftWarehouseButCannotStartNewOperationalWork() {
        ScopedFixture f=assignedEmployeeDraftFixture();
        UUID employee=f.employee(),warehouse=f.warehouse();
        String legacyName=jdbc.queryForObject("SELECT name FROM warehouses WHERE id=?",String.class,bytes(warehouse));
        UUID hiddenDuplicate=UUID.randomUUID();
        jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)",bytes(hiddenDuplicate),"HIDDEN-"+UUID.randomUUID().toString().substring(0,8).toUpperCase(Locale.ROOT),legacyName);
        try {
            var visible=warehouses.get(f.actor(),warehouse);
            assertThat(visible.lifecycleStatus()).isEqualTo("DRAFT");
            assertThat(visible.advisoryWarnings()).isEmpty();
            var eligibility=warehouses.evaluate(f.actor(),warehouse,"PROCUREMENT");
            assertThat(eligibility.eligible()).isFalse();
            assertThat(eligibility.blockers()).contains("WAREHOUSE_NOT_ACTIVE");
        } finally {
            jdbc.update("DELETE FROM authentication_sessions WHERE id=?",bytes(f.session()));
            jdbc.update("DELETE FROM warehouses WHERE id=?",bytes(hiddenDuplicate));
            jdbc.update("DELETE FROM employee_role_assignments WHERE warehouse_assignment_id=?",bytes(f.assignment()));
            jdbc.update("DELETE FROM employee_warehouse_assignments WHERE id=?",bytes(f.assignment()));
            jdbc.update("DELETE FROM warehouses WHERE id=?",bytes(warehouse));
            jdbc.update("DELETE FROM employees WHERE id=?",bytes(employee));
        }
    }

    @Test void warehouseCodeRemainsUnchangedAcrossMasterDataUpdates() {
        Fixture f=fixture();
        try {
            var draft=warehouses.create(f.admin(),new WarehouseService.MasterInput("Immutable identity","OTHER",null,null,null,null,null,null,null,null,null,null,null));
            f.warehouses().add(draft.id());
            String originalCode=draft.warehouseCode();
            var updated=warehouses.update(f.admin(),draft.id(),new WarehouseService.MasterInput("Renamed warehouse","OTHER",null,null,null,null,null,null,null,null,null,null,null),draft.version(),"Correct warehouse name","CORRECTION");
            assertThat(updated.warehouseCode()).isEqualTo(originalCode);
            assertThat(jdbc.queryForObject("SELECT warehouse_code FROM warehouses WHERE id=?",String.class,bytes(draft.id())))
                    .isEqualTo(originalCode);
        } finally { cleanup(f); }
    }

    @Test void draftsRequireAddressBeforeActivationAndRecordAtomicAuditHistory() {
        Fixture f=fixture();
        try {
            var draft=warehouses.create(f.admin(),new WarehouseService.MasterInput("Draft site","DISTRIBUTION_CENTER",null,null,null,null,null,null,null,null,null,null,null));
            f.warehouses().add(draft.id());
            assertThat(draft.warehouseCode()).startsWith("WH-");
            assertThat(draft.lifecycleStatus()).isEqualTo("DRAFT");
            assertThat(draft.allowNewProcurement()).isTrue();
            assertThatThrownBy(()->warehouses.activate(f.admin(),draft.id(),draft.version())).isInstanceOf(ResponseStatusException.class);
            var completed=warehouses.update(f.admin(),draft.id(),new WarehouseService.MasterInput("Draft site","DISTRIBUTION_CENTER",null,"10 Market Road",null,"Pune","Maharashtra","411001",null,null,null,null,null),draft.version(),"Add verified address","CORRECTION");
            var active=warehouses.activate(f.admin(),completed.id(),completed.version());
            assertThat(active.lifecycleStatus()).isEqualTo("ACTIVE");
            assertThat(active.everActivated()).isTrue();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM warehouse_history WHERE warehouse_id=?",Integer.class,bytes(active.id()))).isEqualTo(3);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='WAREHOUSE' AND resource_id=?",Integer.class,bytes(active.id()))).isEqualTo(3);
        } finally { cleanup(f); }
    }

    @Test void operationalControlsAreIndependentAndSafetyBlocksPhysicalCompletion() {
        Fixture f=fixture();
        try {
            var draft=warehouses.create(f.admin(),new WarehouseService.MasterInput("Controls site","DISTRIBUTION_CENTER",null,"10 Market Road",null,"Pune","Maharashtra","411001",null,null,null,null,null));
            f.warehouses().add(draft.id());
            var active=warehouses.activate(f.admin(),draft.id(),draft.version());
            var configured=warehouses.setControls(f.admin(),active.id(),new WarehouseService.ControlsInput(false,true,true,true,false,active.version(),"Pause procurement only"));
            assertThat(warehouses.evaluate(f.admin(),active.id(),"PROCUREMENT").blockers()).contains("OPERATION_DISABLED");
            assertThat(warehouses.evaluate(f.admin(),active.id(),"SALES_ORDER").eligible()).isTrue();
            assertThat(warehouses.evaluate(f.admin(),active.id(),"INCOMING_TRANSFER").eligible()).isTrue();
            var suspended=warehouses.suspend(f.admin(),configured.id(),configured.version(),"SAFETY","Safety review");
            assertThat(warehouses.evaluate(f.admin(),active.id(),"PHYSICAL_RECEIPT").eligible()).isFalse();
            assertThat(warehouses.evaluate(f.admin(),suspended.id(),"EXISTING_COMMITMENT").blockers()).contains("SAFETY_SUSPENSION_BLOCKS_PHYSICAL_MOVEMENT");
            var cleared=warehouses.setControls(f.admin(),suspended.id(),new WarehouseService.ControlsInput(true,true,true,true,false,suspended.version(),"Clear safety hold after inspection"));
            assertThat(warehouses.resume(f.admin(),cleared.id(),cleared.version()).lifecycleStatus()).isEqualTo("ACTIVE");
        } finally { cleanup(f); }
    }

    @Test void closedWarehouseMasterDataCannotBeChanged() {
        Fixture f=fixture();
        try {
            var draft=warehouses.create(f.admin(),new WarehouseService.MasterInput("Closed identity","OTHER",null,null,null,null,null,null,null,null,null,null,null));
            f.warehouses().add(draft.id());
            var closed=warehouses.close(f.admin(),draft.id(),draft.version(),"Close unused draft");
            assertThatThrownBy(()->warehouses.update(f.admin(),closed.id(),new WarehouseService.MasterInput("Changed closed identity","OTHER",null,null,null,null,null,null,null,null,null,null,null),closed.version(),"Attempt closed update",null))
                    .isInstanceOf(ResponseStatusException.class)
                    .extracting(failure->((ResponseStatusException)failure).getStatusCode().value()).isEqualTo(409);
            assertThat(jdbc.queryForObject("SELECT name FROM warehouses WHERE id=?",String.class,bytes(closed.id()))).isEqualTo("Closed identity");
        } finally { cleanup(f); }
    }

    @Test void primaryManagerRequiresActiveInventoryAssignmentAndClearsWhenAssignmentIsRevoked() {
        Fixture f=fixture();
        UUID manager=UUID.randomUUID();
        UUID warehouse=null;
        UUID assignment=UUID.randomUUID();
        try {
            var draft=warehouses.create(f.admin(),new WarehouseService.MasterInput("Manager assignment site","OTHER",null,null,null,null,null,null,null,null,null,null,null));
            warehouse=draft.id();
            f.warehouses().add(warehouse);
            String suffix=manager.toString().substring(0,8).toUpperCase(Locale.ROOT);
            jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",
                    bytes(manager),"PM-"+suffix,manager+"@warehouse.test","Primary manager");

            assertThatThrownBy(()->warehouses.primaryManager(f.admin(),draft.id(),manager,draft.version(),"Reject unassigned manager"))
                    .isInstanceOf(ResponseStatusException.class)
                    .extracting(failure->((ResponseStatusException)failure).getStatusCode().value()).isEqualTo(409);

            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",
                    bytes(assignment),bytes(manager),bytes(warehouse));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,'INVENTORY_MANAGER',?,?)",
                    bytes(UUID.randomUUID()),bytes(manager),bytes(assignment),bytes(warehouse));
            var designated=warehouses.primaryManager(f.admin(),warehouse,manager,draft.version(),"Assign verified inventory manager");
            assertThat(designated.primaryManagerEmployeeId()).isEqualTo(manager.toString());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='WAREHOUSE' AND resource_id=? AND action='PRIMARY_MANAGER_DESIGNATED'",Integer.class,bytes(warehouse))).isEqualTo(1);

            employeeManagement.revokeWarehouse(f.admin(),manager,assignment);
            assertThat(jdbc.queryForObject("SELECT primary_manager_employee_id FROM warehouses WHERE id=?",byte[].class,bytes(warehouse))).isNull();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='WAREHOUSE' AND resource_id=? AND action='PRIMARY_MANAGER_REMOVED'",Integer.class,bytes(warehouse))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM employee_warehouse_assignments WHERE id=?",Boolean.class,bytes(assignment))).isTrue();
        } finally {
            if(warehouse!=null) warehouses.clearPrimaryManagerForEmployee(manager,f.employee(),warehouse);
            jdbc.update("DELETE FROM security_audit_events WHERE subject_employee_id=?",bytes(manager));
            cleanup(f);
            jdbc.update("DELETE FROM employees WHERE id=?",bytes(manager));
        }
    }

    @Test void allocatorSerializesConcurrentCodesAndSkipsExistingCodeCollisions() throws Exception {
        Fixture f=fixture();
        try {
            jdbc.update("UPDATE warehouse_code_allocator SET next_value=9 WHERE allocator_key='WAREHOUSE'");
            UUID legacy=UUID.randomUUID();
            jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)",bytes(legacy),"WH-000009","Legacy code collision");
            f.warehouses().add(legacy);
            var barrier=new CyclicBarrier(3);
            try(var pool=Executors.newFixedThreadPool(2)) {
                var a=pool.submit(()->createAtBarrier(barrier,f,"Concurrent A"));
                var b=pool.submit(()->createAtBarrier(barrier,f,"Concurrent B"));
                barrier.await(10,TimeUnit.SECONDS);
                String first=a.get(20,TimeUnit.SECONDS),second=b.get(20,TimeUnit.SECONDS);
                assertThat(first).isNotEqualTo(second);
                assertThat(first).doesNotContain("000009");
                assertThat(second).doesNotContain("000009");
            }
        } finally { cleanup(f); }
    }

    @Test void concurrentFinalClosuresCannotCloseTheLastPreviouslyActivatedWarehouse() throws Exception {
        int openBefore=jdbc.queryForObject("SELECT COUNT(*) FROM warehouses WHERE ever_activated=TRUE AND lifecycle_status<>'CLOSED'",Integer.class);
        Fixture f=fixture();
        try {
            var first=activeClosing(f,"Closure race A");
            var second=activeClosing(f,"Closure race B");
            var barrier=new CyclicBarrier(3);
            try(var pool=Executors.newFixedThreadPool(2)) {
                var a=pool.submit(()->closeAtBarrier(barrier,f.admin(),first.id(),first.version()));
                var b=pool.submit(()->closeAtBarrier(barrier,f.admin(),second.id(),second.version()));
                barrier.await(10,TimeUnit.SECONDS);
                var results=List.of(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS));
                if(openBefore==0) assertThat(results).containsExactlyInAnyOrder(true,false);
                else assertThat(results).containsExactly(true,true);
                int fixtureClosed=jdbc.queryForObject("SELECT COUNT(*) FROM warehouses WHERE id IN (?,?) AND lifecycle_status='CLOSED'",Integer.class,bytes(first.id()),bytes(second.id()));
                assertThat(fixtureClosed).isEqualTo(openBefore==0?1:2);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM warehouses WHERE ever_activated=TRUE AND lifecycle_status<>'CLOSED'",Integer.class))
                        .isEqualTo(Math.max(1,openBefore));
            }
        } finally { cleanup(f); }
    }

    private String createAtBarrier(CyclicBarrier barrier,Fixture f,String name) throws Exception {
        barrier.await(10,TimeUnit.SECONDS);
        var created=new TransactionTemplate(transactions).execute(s->warehouses.create(f.admin(),new WarehouseService.MasterInput(name,"OTHER",null,null,null,null,null,null,null,null,null,null,null)));
        f.warehouses().add(created.id());
        return created.warehouseCode();
    }
    private boolean closeAtBarrier(CyclicBarrier barrier,Jwt actor,UUID id,long version) {
        try {
            barrier.await(10,TimeUnit.SECONDS);
            new TransactionTemplate(transactions).execute(s->warehouses.close(actor,id,version,"Close warehouse after reconciliation"));
            return true;
        } catch(ResponseStatusException conflict) { if(conflict.getStatusCode().value()!=409) throw conflict; return false; }
        catch(Exception failure) { throw new IllegalStateException(failure); }
    }
    private WarehouseService.WarehouseResponse activeClosing(Fixture f,String name) {
        var draft=warehouses.create(f.admin(),new WarehouseService.MasterInput(name,"DISTRIBUTION_CENTER",null,"10 Market Road",null,"Pune","Maharashtra","411001",null,null,null,null,null));
        f.warehouses().add(draft.id());
        var active=warehouses.activate(f.admin(),draft.id(),draft.version());
        return warehouses.beginClosure(f.admin(),active.id(),active.version(),"Facility closure planned");
    }
    private Fixture fixture() {
        UUID employee=UUID.randomUUID(),session=UUID.randomUUID(); String suffix=employee.toString().substring(0,8).toUpperCase(Locale.ROOT);
        new TransactionTemplate(transactions).executeWithoutResult(s->{
            jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",bytes(employee),"W-"+suffix,employee+"@warehouse.test","Warehouse admin");
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",bytes(UUID.randomUUID()),bytes(employee));
            jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,CURRENT_TIMESTAMP(6))",bytes(session),bytes(employee));
        });
        Jwt admin=Jwt.withTokenValue("warehouse-test").header("alg","RS256").subject(employee.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();
        return new Fixture(employee,session,admin,Collections.synchronizedList(new ArrayList<>()));
    }
    private ScopedFixture assignedEmployeeDraftFixture() {
        UUID employee=UUID.randomUUID(),session=UUID.randomUUID(),warehouse=UUID.randomUUID(),assignment=UUID.randomUUID();
        String suffix=employee.toString().substring(0,8).toUpperCase(Locale.ROOT);
        new TransactionTemplate(transactions).executeWithoutResult(s->{
            jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?, 'ACTIVE')",
                    bytes(employee),"LEG-"+suffix,employee+"@warehouse.test","Legacy employee");
            jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)",
                    bytes(warehouse),"LEGACY-"+suffix,"Legacy assigned draft");
            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",
                    bytes(assignment),bytes(employee),bytes(warehouse));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,'WAREHOUSE_STAFF',?,?)",
                    bytes(UUID.randomUUID()),bytes(employee),bytes(assignment),bytes(warehouse));
            jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR,CURRENT_TIMESTAMP(6))",
                    bytes(session),bytes(employee));
        });
        Jwt actor=Jwt.withTokenValue("legacy-assignment").header("alg","RS256").subject(employee.toString())
                .claim("sid",session.toString()).claim("authorization_version",0L).build();
        return new ScopedFixture(employee,session,warehouse,assignment,actor);
    }
    private void cleanup(Fixture f) {
        new TransactionTemplate(transactions).executeWithoutResult(s->{
            for(UUID id:f.warehouses()) {
                jdbc.update("DELETE FROM business_audit_events WHERE resource_type='WAREHOUSE' AND resource_id=?",bytes(id));
                jdbc.update("DELETE FROM warehouse_history WHERE warehouse_id=?",bytes(id));
                jdbc.update("DELETE FROM employee_role_assignments WHERE warehouse_id=?",bytes(id));
                jdbc.update("DELETE FROM employee_warehouse_assignments WHERE warehouse_id=?",bytes(id));
                jdbc.update("DELETE FROM warehouses WHERE id=?",bytes(id));
            }
            jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id=?",bytes(f.employee()));
            jdbc.update("DELETE FROM authentication_sessions WHERE employee_id=?",bytes(f.employee()));
            jdbc.update("DELETE FROM employees WHERE id=?",bytes(f.employee()));
        });
    }
    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    private static UUID uuid(byte[] value) { var buffer=ByteBuffer.wrap(value); return new UUID(buffer.getLong(),buffer.getLong()); }
    private record Fixture(UUID employee,UUID session,Jwt admin,List<UUID> warehouses) { }
    private record ScopedFixture(UUID employee,UUID session,UUID warehouse,UUID assignment,Jwt actor) { }
}
