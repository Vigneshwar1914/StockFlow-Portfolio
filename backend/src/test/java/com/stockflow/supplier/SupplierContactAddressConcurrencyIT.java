package com.stockflow.supplier;

import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class SupplierContactAddressConcurrencyIT {
    @Autowired SupplierCatalogueService suppliers;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    @Test void concurrentPrimaryContactPromotionsPreserveOneActivePrimaryAndBothAudits() throws Exception {
        Fixture f = fixture("Contact promotion race");
        try {
            runTogether(
                    () -> suppliers.replaceContact(f.first(), f.supplierId(), f.contacts().get(1),
                            new SupplierCatalogueService.ContactInput("Promoted A", null, "a@race.test", null, true)),
                    () -> suppliers.replaceContact(f.second(), f.supplierId(), f.contacts().get(2),
                            new SupplierCatalogueService.ContactInput("Promoted B", null, "b@race.test", null, true)));

            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM supplier_contacts WHERE supplier_id=? AND active=TRUE AND is_primary=TRUE", Integer.class, bytes(f.supplierId()))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM supplier_contacts WHERE supplier_id=? AND active=TRUE", Integer.class, bytes(f.supplierId()))).isEqualTo(3);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='SUPPLIER' AND resource_id=? AND action='CONTACT_CHANGED'", Integer.class, bytes(f.supplierId()))).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT lifecycle_status FROM suppliers WHERE id=?", String.class, bytes(f.supplierId()))).isEqualTo("ACTIVE");
        } finally { cleanup(f); }
    }

    @Test void concurrentDefaultAddressPromotionsPreserveOneDefaultAndBothAudits() throws Exception {
        Fixture f = fixture("Address promotion race");
        try {
            runTogether(
                    () -> suppliers.replaceAddress(f.first(), f.supplierId(), f.addresses().get(1),
                            address("BILLING", "Promoted Billing A", true)),
                    () -> suppliers.replaceAddress(f.second(), f.supplierId(), f.addresses().get(1),
                            address("BILLING", "Promoted Billing B", true)));

            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM supplier_addresses WHERE supplier_id=? AND address_type='BILLING' AND active=TRUE AND is_default=TRUE", Integer.class, bytes(f.supplierId()))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM supplier_addresses WHERE supplier_id=? AND address_type='REGISTERED' AND active=TRUE AND is_default=TRUE", Integer.class, bytes(f.supplierId()))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='SUPPLIER' AND resource_id=? AND action='ADDRESS_CHANGED'", Integer.class, bytes(f.supplierId()))).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT lifecycle_status FROM suppliers WHERE id=?", String.class, bytes(f.supplierId()))).isEqualTo("ACTIVE");
        } finally { cleanup(f); }
    }

    private void runTogether(Runnable first, Runnable second) throws Exception {
        var barrier = new CyclicBarrier(3);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> inTransaction(barrier, first));
            var b = pool.submit(() -> inTransaction(barrier, second));
            barrier.await(10, TimeUnit.SECONDS);
            a.get(20, TimeUnit.SECONDS);
            b.get(20, TimeUnit.SECONDS);
        }
    }

    private void inTransaction(CyclicBarrier barrier, Runnable action) {
        try { barrier.await(10, TimeUnit.SECONDS); }
        catch (Exception failure) { throw new IllegalStateException("Concurrent operation did not reach its start barrier.", failure); }
        new TransactionTemplate(transactions).executeWithoutResult(status -> action.run());
    }

    private Fixture fixture(String name) {
        Jwt first = principal(), second = principal(), reviewer = superAdmin();
        return new TransactionTemplate(transactions).execute(status -> {
            var draft = suppliers.create(first, new SupplierCatalogueService.SupplierInput(name, null, "DISTRIBUTOR", "UNREGISTERED", null, null, "CREDIT", 30, null, new BigDecimal("0.00"), null));
            suppliers.addContact(first, draft.id(), new SupplierCatalogueService.ContactInput("Primary", null, "primary@race.test", null, true));
            suppliers.addContact(first, draft.id(), new SupplierCatalogueService.ContactInput("Candidate A", null, "candidate-a@race.test", null, false));
            suppliers.addContact(first, draft.id(), new SupplierCatalogueService.ContactInput("Candidate B", null, "candidate-b@race.test", null, false));
            suppliers.addAddress(first, draft.id(), address("REGISTERED", "Registered", true));
            suppliers.addAddress(first, draft.id(), address("BILLING", "Billing A", false));
            suppliers.addAddress(first, draft.id(), address("BILLING", "Billing B", false));
            var ready = suppliers.get(first, draft.id());
            var submitted = suppliers.submit(first, draft.id(), ready.version());
            var active = suppliers.decide(reviewer, draft.id(), submitted.version(), "APPROVED", "Activate concurrency fixture");
            List<UUID> billingIds = jdbc.query("SELECT id FROM supplier_addresses WHERE supplier_id=? AND address_type='BILLING' AND active=TRUE ORDER BY id",
                    (rs, row) -> uuid(rs.getBytes(1)), bytes(active.id()));
            return new Fixture(active.id(), first, second, reviewer,
                    active.contacts().stream().map(SupplierCatalogueService.ContactResponse::id).toList(),
                    billingIds);
        });
    }

    private static SupplierCatalogueService.AddressInput address(String type, String line, boolean defaultAddress) {
        return new SupplierCatalogueService.AddressInput(type, line, null, "Pune", "Maharashtra", "411001", defaultAddress);
    }

    private Jwt principal() { return principal("PROCUREMENT_MANAGER"); }
    private Jwt superAdmin() { return principal("SUPER_ADMIN"); }
    private Jwt principal(String role) {
        UUID id = UUID.randomUUID(); String suffix = id.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')", bytes(id), "C-" + suffix, id + "@stockflow.test", "Concurrent Supplier");
        if (role.equals("SUPER_ADMIN")) jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')", bytes(UUID.randomUUID()), bytes(id));
        else {
            UUID warehouse = UUID.randomUUID(), assignment = UUID.randomUUID();
            jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)", bytes(warehouse), "CW-" + suffix, "Concurrent Warehouse");
            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)", bytes(assignment), bytes(id), bytes(warehouse));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,?,?,?)", bytes(UUID.randomUUID()), bytes(id), role, bytes(assignment), bytes(warehouse));
            jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,?,?)", bytes(UUID.randomUUID()), bytes(id), role, bytes(id));
        }
        UUID session = UUID.randomUUID();
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,CURRENT_TIMESTAMP(6))", bytes(session), bytes(id));
        return Jwt.withTokenValue("supplier-concurrency").header("alg", "RS256").subject(id.toString()).claim("sid", session.toString()).claim("authorization_version", 0L).build();
    }

    private void cleanup(Fixture f) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            UUID first = UUID.fromString(f.first().getSubject()), second = UUID.fromString(f.second().getSubject()), reviewer = UUID.fromString(f.reviewer().getSubject());
            jdbc.update("DELETE FROM business_audit_events WHERE resource_type='SUPPLIER' AND resource_id=?", bytes(f.supplierId()));
            jdbc.update("DELETE FROM supplier_approval_history WHERE supplier_id=?", bytes(f.supplierId()));
            jdbc.update("DELETE FROM supplier_contacts WHERE supplier_id=?", bytes(f.supplierId()));
            jdbc.update("DELETE FROM supplier_addresses WHERE supplier_id=?", bytes(f.supplierId()));
            jdbc.update("DELETE FROM suppliers WHERE id=?", bytes(f.supplierId()));
            jdbc.update("DELETE FROM employee_global_grants WHERE employee_id IN (?,?)", bytes(first), bytes(second));
            jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id IN (?,?,?)", bytes(first), bytes(second), bytes(reviewer));
            byte[] w1 = jdbc.queryForObject("SELECT warehouse_id FROM employee_warehouse_assignments WHERE employee_id=?", byte[].class, bytes(first));
            byte[] w2 = jdbc.queryForObject("SELECT warehouse_id FROM employee_warehouse_assignments WHERE employee_id=?", byte[].class, bytes(second));
            jdbc.update("DELETE FROM employee_warehouse_assignments WHERE employee_id IN (?,?)", bytes(first), bytes(second));
            jdbc.update("DELETE FROM authentication_sessions WHERE employee_id IN (?,?,?)", bytes(first), bytes(second), bytes(reviewer));
            jdbc.update("DELETE FROM warehouses WHERE id IN (?,?)", w1, w2);
            jdbc.update("DELETE FROM employees WHERE id IN (?,?,?)", bytes(first), bytes(second), bytes(reviewer));
        });
    }

    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    private static UUID uuid(byte[] bytes) { ByteBuffer b=ByteBuffer.wrap(bytes); return new UUID(b.getLong(),b.getLong()); }
    private record Fixture(UUID supplierId, Jwt first, Jwt second, Jwt reviewer, List<UUID> contacts, List<UUID> addresses) { }
}
