package com.stockflow.supplier;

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
import java.math.BigDecimal;
import java.util.UUID;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers=TestDatabaseGuard.class)
class SupplierCatalogueIT {
    @Autowired SupplierCatalogueService suppliers;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    @Test void explicitGlobalGrantCreatesAndIndependentlyApprovesCompleteSupplier() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            try {
            Jwt maker=principal("PROCUREMENT_MANAGER",true);
            Jwt reviewer=principal("SUPER_ADMIN",true);
            var incomplete=suppliers.create(maker,new SupplierCatalogueService.SupplierInput(null,null,null,"UNCONFIGURED",null,null,null,null,null,null,null));
            assertThat(incomplete.supplierCode()).matches("SUP-[0-9]{6,}");
            assertThatThrownBy(()->suppliers.submit(maker,incomplete.id(),incomplete.version())).isInstanceOf(IllegalArgumentException.class);
            suppliers.update(maker,incomplete.id(),new SupplierCatalogueService.SupplierInput("Acme Traders",null,"DISTRIBUTOR","UNREGISTERED",null,null,"CREDIT",30,0,new BigDecimal("0.00"),null),incomplete.version());
            suppliers.addContact(maker,incomplete.id(),new SupplierCatalogueService.ContactInput("Primary Contact",null,"sales@acme.test",null,true));
            suppliers.addAddress(maker,incomplete.id(),new SupplierCatalogueService.AddressInput("REGISTERED","12 Market Road",null,"Pune","Maharashtra","411001",true));
            var draft=suppliers.get(maker,incomplete.id());
            var submitted=suppliers.submit(maker,draft.id(),draft.version());
            var active=suppliers.decide(reviewer,submitted.id(),submitted.version(),"APPROVED","Independent approval");
            assertThat(active.lifecycleStatus()).isEqualTo("ACTIVE");
            assertThat(active.paymentTermType()).isEqualTo("CREDIT");
            assertThat(active.addresses()).anySatisfy(address->assertThat(address.type()).isEqualTo("REGISTERED"));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM supplier_approval_history WHERE supplier_id=?",Integer.class,bytes(active.id()))).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='SUPPLIER' AND resource_id=?",Integer.class,bytes(active.id()))).isGreaterThanOrEqualTo(4);
            var duplicate=suppliers.create(maker,new SupplierCatalogueService.SupplierInput("Acme Traders",null,null,"UNREGISTERED",null,null,null,null,null,null,null));
            assertThat(duplicate.duplicateWarnings()).contains("A supplier with the same legal business name already exists.");
            var page=suppliers.search(maker,"Acme Traders",null,null,0,25);
            assertThat(page.totalElements()).isEqualTo(2);
            assertThat(page.content()).anySatisfy(item->assertThat(item.duplicateWarnings()).contains("A supplier with the same legal business name already exists."));
            } finally { status.setRollbackOnly(); }
        });
    }

    @Test void warehouseScopedProcurementRoleDoesNotGrantGlobalSupplierMutation() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            try {
            Jwt warehouseOnly=principal("PROCUREMENT_MANAGER",false);
            assertThatThrownBy(()->suppliers.create(warehouseOnly,new SupplierCatalogueService.SupplierInput(null,null,null,"UNCONFIGURED",null,null,null,null,null,null,null)))
                    .isInstanceOf(AccessDeniedException.class);
            } finally { status.setRollbackOnly(); }
        });
    }

    @Test void activeSupplierCannotLoseItsOnlyUsablePrimaryContact() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            try {
                Jwt maker=principal("PROCUREMENT_MANAGER",true), reviewer=principal("SUPER_ADMIN",true);
                var active=activeSupplier(maker,reviewer,"Primary Contact Guard");
                var primary=active.contacts().getFirst();

                assertThatThrownBy(() -> suppliers.deactivateContact(maker,active.id(),primary.id(),"Remove primary"))
                        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
                assertThatThrownBy(() -> suppliers.replaceContact(maker,active.id(),primary.id(),
                        new SupplierCatalogueService.ContactInput("Replacement",null,"new@example.test",null,false)))
                        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
                assertThat(suppliers.get(maker,active.id()).contacts()).singleElement()
                        .satisfies(contact -> assertThat(contact.primary()).isTrue());
            } finally { status.setRollbackOnly(); }
        });
    }

    @Test void billingDefaultsToRegisteredAddressWhenOnlyNondefaultBillingAddressExists() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            try {
                Jwt maker=principal("PROCUREMENT_MANAGER",true);
                var draft=suppliers.create(maker,new SupplierCatalogueService.SupplierInput("Billing Fallback",null,"OTHER","UNREGISTERED",null,null,null,null,null,null,null));
                suppliers.addAddress(maker,draft.id(),new SupplierCatalogueService.AddressInput("REGISTERED","1 Registered Road",null,"Pune","Maharashtra","411001",true));
                suppliers.addAddress(maker,draft.id(),new SupplierCatalogueService.AddressInput("BILLING","2 Billing Road",null,"Pune","Maharashtra","411001",false));

                var billing=suppliers.get(maker,draft.id()).addresses().stream()
                        .filter(address -> address.type().equals("BILLING") && address.defaultAddress()).toList();
                assertThat(billing).singleElement().satisfies(address -> {
                    assertThat(address.line1()).isEqualTo("1 Registered Road");
                    assertThat(address.city()).isEqualTo("Pune");
                });
            } finally { status.setRollbackOnly(); }
        });
    }

    @Test void auditorSupplierReadDoesNotExposeContactOrAddressDetails() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            try {
                Jwt manager=principal("PROCUREMENT_MANAGER",true), auditor=principal("AUDITOR",true);
                var draft=suppliers.create(manager,new SupplierCatalogueService.SupplierInput("Redacted Supplier",null,"OTHER","REGISTERED",testGstin(UUID.randomUUID()),null,"CREDIT",30,null,null,"Private note"));
                suppliers.addContact(manager,draft.id(),new SupplierCatalogueService.ContactInput("Private Contact",null,"private@example.test",null,true));
                suppliers.addAddress(manager,draft.id(),new SupplierCatalogueService.AddressInput("REGISTERED","9 Private Road",null,"Pune","Maharashtra","411001",true));

                var response=suppliers.get(auditor,draft.id());
                assertThat(response.contacts()).isEmpty();
                assertThat(response.addresses()).isEmpty();
                assertThat(response.gstin()).isNull();
                assertThat(response.paymentTermType()).isNull();
                assertThat(response.internalNotes()).isNull();
            } finally { status.setRollbackOnly(); }
        });
    }

    @Test void catalogueAndCommercialReadersCannotSeeOrSearchSupplierGstin() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            try {
                Jwt manager=principal("PROCUREMENT_MANAGER",true);
                String gstin=testGstin(UUID.randomUUID());
                var supplier=suppliers.create(manager,new SupplierCatalogueService.SupplierInput(
                        "GST Restricted Demo",null,"DISTRIBUTOR","REGISTERED",gstin,null,"IMMEDIATE",null,5,null,null));
                Jwt reader=principal("AUDITOR",true); // Batch 2.4 grants both catalogue and commercial reads.
                assertThat(suppliers.get(reader,supplier.id()).gstin()).isNull();
                var page=suppliers.search(reader,"GST Restricted Demo",null,null,0,25);
                assertThat(page.content()).singleElement().satisfies(item -> assertThat(item.gstin()).isNull());
                assertThatThrownBy(() -> suppliers.search(reader,null,null,gstin,0,25))
                        .isInstanceOf(AccessDeniedException.class);
                assertThat(suppliers.get(manager,supplier.id()).gstin()).isEqualTo(gstin);
                assertThat(suppliers.search(manager,null,null,gstin,0,25).content())
                        .anySatisfy(item -> assertThat(item.gstin()).isEqualTo(gstin));
            } finally { status.setRollbackOnly(); }
        });
    }

    @Test void duplicateGstinIsRejectedAsAConflictByTheDatabaseConstraint() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            try {
                Jwt maker=principal("PROCUREMENT_MANAGER",true);
                String gstin=testGstin(UUID.randomUUID());
                assertThat(GstinValidator.normalizeAndValidate(gstin)).isEqualTo(gstin);
                var registered=new SupplierCatalogueService.SupplierInput(null,null,null,"REGISTERED",gstin,null,null,null,null,null,null);
                suppliers.create(maker,registered);
                assertThatThrownBy(() -> suppliers.create(maker,registered))
                        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                        .satisfies(error -> assertThat(((org.springframework.web.server.ResponseStatusException)error).getStatusCode())
                                .isEqualTo(org.springframework.http.HttpStatus.CONFLICT));
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM suppliers WHERE gstin=?",Integer.class,gstin)).isEqualTo(1);
            } finally { status.setRollbackOnly(); }
        });
    }

    @Test void concurrentSupplierCreatesCannotReserveTheSameGstinTwice() throws Exception {
        var actors=new TransactionTemplate(transactions).execute(status -> List.of(
                principal("PROCUREMENT_MANAGER",true),principal("PROCUREMENT_MANAGER",true)));
        UUID first=UUID.fromString(actors.get(0).getSubject()),second=UUID.fromString(actors.get(1).getSubject());
        String gstin=testGstin(UUID.randomUUID());
        List<ConcurrentSupplierCreate> results=List.of();
        try (var pool=Executors.newFixedThreadPool(2)) {
            var barrier=new CyclicBarrier(2);
            var one=pool.submit(() -> concurrentRegisteredCreate(barrier,actors.get(0),gstin));
            var two=pool.submit(() -> concurrentRegisteredCreate(barrier,actors.get(1),gstin));
            results=List.of(one.get(30,TimeUnit.SECONDS),two.get(30,TimeUnit.SECONDS));
            assertThat(results.stream().filter(ConcurrentSupplierCreate::created).count()).isOne();
        } finally { cleanupConcurrentGstin(first,second,results.stream().map(ConcurrentSupplierCreate::supplierId).filter(java.util.Objects::nonNull).toList()); }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM suppliers WHERE gstin=?",Integer.class,gstin)).isZero();
    }

    @Test void submittedVersionIsImmutableAndSuperAdminMakerCannotApproveTheirOwnSupplier() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            try {
                Jwt maker=principal("SUPER_ADMIN",true), reviewer=principal("SUPER_ADMIN",true);
                var draft=suppliers.create(maker,new SupplierCatalogueService.SupplierInput("Independent Review",null,"OTHER","UNREGISTERED",null,null,null,null,null,null,null));
                suppliers.addContact(maker,draft.id(),new SupplierCatalogueService.ContactInput("Primary",null,"primary@example.test",null,true));
                suppliers.addAddress(maker,draft.id(),new SupplierCatalogueService.AddressInput("REGISTERED","1 Registered Road",null,"Pune","Maharashtra","411001",true));
                var ready=suppliers.get(maker,draft.id());
                var submitted=suppliers.submit(maker,draft.id(),ready.version());

                assertThatThrownBy(() -> suppliers.update(maker,draft.id(),new SupplierCatalogueService.SupplierInput(null,"Changed",null,null,null,null,null,null,null,null,null),submitted.version()))
                        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
                assertThatThrownBy(() -> suppliers.decide(maker,draft.id(),submitted.version(),"APPROVED","Self approval"))
                        .isInstanceOf(AccessDeniedException.class);
                assertThat(suppliers.get(maker,draft.id()).lifecycleStatus()).isEqualTo("PENDING_APPROVAL");
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM supplier_approval_history WHERE supplier_id=? AND decision='APPROVED'",Integer.class,bytes(draft.id()))).isZero();

                assertThat(suppliers.decide(reviewer,draft.id(),submitted.version(),"APPROVED","Independent Super Admin approval").lifecycleStatus())
                        .isEqualTo("ACTIVE");
            } finally { status.setRollbackOnly(); }
        });
    }

    @Test void sensitiveAmendmentsKeepApprovedValuesAndBlockArchivalUntilIndependentDecision() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            try {
                Jwt maker=principal("SUPER_ADMIN",true), reviewer=principal("SUPER_ADMIN",true);
                var active=activeSupplier(maker,reviewer,"Original Supplier Name");
                var suspended=suppliers.transition(maker,active.id(),active.version(),"suspend","Compliance review");
                UUID amendment=suppliers.submitAmendment(maker,suspended.id(),suspended.version(),
                        new SupplierCatalogueService.AmendmentInput("Corrected Supplier Name",null,null,null,"Correct legal name"));

                assertThat(suppliers.get(maker,suspended.id()).legalName()).isEqualTo("Original Supplier Name");
                assertThatThrownBy(() -> suppliers.update(maker,suspended.id(),new SupplierCatalogueService.SupplierInput("Bypassed Name",null,null,null,null,null,null,null,null,null,null),suspended.version()))
                        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
                assertThatThrownBy(() -> suppliers.transition(maker,suspended.id(),suspended.version(),"archive","Archive pending amendment"))
                        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
                assertThatThrownBy(() -> suppliers.decideAmendment(maker,suspended.id(),amendment,"APPROVED","Self approval"))
                        .isInstanceOf(AccessDeniedException.class);

                var decided=suppliers.decideAmendment(reviewer,suspended.id(),amendment,"APPROVED","Independent amendment approval");
                assertThat(decided.legalName()).isEqualTo("Corrected Supplier Name");
                assertThat(decided.lifecycleStatus()).isEqualTo("SUSPENDED");
            } finally { status.setRollbackOnly(); }
        });
    }

    private SupplierCatalogueService.SupplierResponse activeSupplier(Jwt maker,Jwt reviewer,String legalName) {
        var draft=suppliers.create(maker,new SupplierCatalogueService.SupplierInput(legalName,null,"DISTRIBUTOR","UNREGISTERED",null,null,null,null,null,null,null));
        suppliers.addContact(maker,draft.id(),new SupplierCatalogueService.ContactInput("Primary",null,"primary@example.test",null,true));
        suppliers.addAddress(maker,draft.id(),new SupplierCatalogueService.AddressInput("REGISTERED","1 Registered Road",null,"Pune","Maharashtra","411001",true));
        var ready=suppliers.get(maker,draft.id());
        var submitted=suppliers.submit(maker,draft.id(),ready.version());
        return suppliers.decide(reviewer,draft.id(),submitted.version(),"APPROVED","Independent approval");
    }

    private ConcurrentSupplierCreate concurrentRegisteredCreate(CyclicBarrier barrier,Jwt maker,String gstin) throws Exception {
        barrier.await(10,TimeUnit.SECONDS);
        try {
            var created=suppliers.create(maker,new SupplierCatalogueService.SupplierInput("Concurrent GST Supplier",null,"OTHER","REGISTERED",gstin,null,null,null,null,null,null));
            return new ConcurrentSupplierCreate(true,created.id());
        } catch(org.springframework.web.server.ResponseStatusException conflict) { return new ConcurrentSupplierCreate(false,null); }
    }

    private void cleanupConcurrentGstin(UUID first,UUID second,List<UUID> suppliersCreated) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            for(UUID supplierId:suppliersCreated) {
                jdbc.update("DELETE FROM business_audit_events WHERE resource_type='SUPPLIER' AND resource_id=?",bytes(supplierId));
                jdbc.update("DELETE FROM suppliers WHERE id=?",bytes(supplierId));
            }
            jdbc.update("DELETE FROM business_audit_events WHERE actor_employee_id IN (?,?)",bytes(first),bytes(second));
            jdbc.update("DELETE FROM employee_global_grants WHERE employee_id IN (?,?)",bytes(first),bytes(second));
            jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id IN (?,?)",bytes(first),bytes(second));
            byte[] firstWarehouse=jdbc.queryForObject("SELECT warehouse_id FROM employee_warehouse_assignments WHERE employee_id=?",byte[].class,bytes(first));
            byte[] secondWarehouse=jdbc.queryForObject("SELECT warehouse_id FROM employee_warehouse_assignments WHERE employee_id=?",byte[].class,bytes(second));
            jdbc.update("DELETE FROM employee_warehouse_assignments WHERE employee_id IN (?,?)",bytes(first),bytes(second));
            jdbc.update("DELETE FROM authentication_sessions WHERE employee_id IN (?,?)",bytes(first),bytes(second));
            jdbc.update("DELETE FROM warehouses WHERE id IN (?,?)",firstWarehouse,secondWarehouse);
            jdbc.update("DELETE FROM employees WHERE id IN (?,?)",bytes(first),bytes(second));
        });
    }

    private static String testGstin(UUID identity) {
        String prefix="27AAAAA"+String.format(java.util.Locale.ROOT,"%04d",Math.floorMod(identity.hashCode(),10_000))+"F1Z";
        String alphabet="0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        int sum=0;
        for(int i=0;i<prefix.length();i++) {
            int product=alphabet.indexOf(prefix.charAt(i))*((i%2==0)?1:2);
            sum+=product/36+product%36;
        }
        return prefix+alphabet.charAt((36-sum%36)%36);
    }

    private record ConcurrentSupplierCreate(boolean created,UUID supplierId) { }

    private Jwt principal(String role,boolean global) {
        UUID id=UUID.randomUUID(); String suffix=id.toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",bytes(id),"T-"+suffix,id+"@stockflow.test","Test User");
        if(role.equals("SUPER_ADMIN")) jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",bytes(UUID.randomUUID()),bytes(id));
        else {
            UUID warehouse=UUID.randomUUID(),assignment=UUID.randomUUID();
            jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)",bytes(warehouse),"WH-"+suffix,"Test warehouse");
            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",bytes(assignment),bytes(id),bytes(warehouse));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,?,?,?)",bytes(UUID.randomUUID()),bytes(id),role,bytes(assignment),bytes(warehouse));
            if(global) jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,?,?)",bytes(UUID.randomUUID()),bytes(id),role,bytes(id));
        }
        UUID session=UUID.randomUUID();
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,CURRENT_TIMESTAMP(6))",bytes(session),bytes(id));
        return Jwt.withTokenValue("supplier-test").header("alg","RS256").subject(id.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();
    }

    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
}
