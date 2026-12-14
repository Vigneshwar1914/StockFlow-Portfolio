package com.stockflow.warehouse;

import com.stockflow.catalogue.ProductCatalogueService;
import com.stockflow.inventory.ProductWarehouseMappingService;
import com.stockflow.platform.database.TestDatabaseGuard;
import com.stockflow.warehouse.WarehouseService;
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
import org.springframework.web.server.ResponseStatusException;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class ProductWarehouseMappingConcurrencyIT {
    @Autowired ProductWarehouseMappingService mappings;
    @Autowired ProductCatalogueService products;
    @Autowired WarehouseService warehouses;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void concurrentCreationOfTheSameProductWarehousePairLeavesOneMapping() throws Exception {
        Fixture f = fixture();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier start = new CyclicBarrier(2);
            List<Future<String>> outcomes = List.of(
                    pool.submit(() -> createAfterBarrier(start, f)),
                    pool.submit(() -> createAfterBarrier(start, f)));
            List<String> results = List.of(outcomes.get(0).get(30, TimeUnit.SECONDS), outcomes.get(1).get(30, TimeUnit.SECONDS));
            assertThat(results).containsExactlyInAnyOrder("CREATED", "CONFLICT");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_warehouse_mappings WHERE product_id=? AND warehouse_id=?",
                    Integer.class, bytes(f.product()), bytes(f.warehouse()))).isEqualTo(1);
        } finally {
            pool.shutdownNow();
            cleanup(f);
        }
    }

    @Test
    void concurrentThresholdUpdatesUseTheVersionToRejectTheStaleCommand() throws Exception {
        Fixture f = fixture();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var mapping = tx(() -> mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Threshold race mapping")));
            CyclicBarrier start = new CyclicBarrier(2);
            List<Future<String>> outcomes = List.of(
                    pool.submit(() -> thresholdAfterBarrier(start, f, mapping.id(), "0")),
                    pool.submit(() -> thresholdAfterBarrier(start, f, mapping.id(), "1")));
            List<String> results = List.of(outcomes.get(0).get(30, TimeUnit.SECONDS), outcomes.get(1).get(30, TimeUnit.SECONDS));
            assertThat(results).containsExactlyInAnyOrder("UPDATED", "CONFLICT");
            assertThat(jdbc.queryForObject("SELECT version FROM product_warehouse_mappings WHERE id=?", Long.class, bytes(mapping.id()))).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='PRODUCT_WAREHOUSE_MAPPING' AND resource_id=? AND action='THRESHOLDS_CHANGED'",
                    Integer.class, bytes(mapping.id()))).isEqualTo(1);
        } finally {
            pool.shutdownNow();
            cleanup(f);
        }
    }

    @Test
    void mappingEnablementRacingProductInactivityNeverLeavesTheOperationConfigurationEligible() throws Exception {
        Fixture f = fixture();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var mapping = tx(() -> mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Product lifecycle race mapping")));
            CyclicBarrier start = new CyclicBarrier(2);
            Future<String> activation = pool.submit(() -> afterBarrier(start, () -> {
                try {
                    tx(() -> mappings.enable(f.admin(), mapping.id(), new ProductWarehouseMappingService.VersionedReason(0L, "Race activation")));
                    return "ENABLED";
                } catch (ResponseStatusException blocked) { return "BLOCKED"; }
            }));
            Future<String> deactivation = pool.submit(() -> afterBarrier(start, () -> tx(() -> {
                products.deactivate(f.admin(), f.product(), new ProductCatalogueService.LifecycleCommand(0L, "Race product deactivation"));
                return "INACTIVE";
            })));
            assertThat(activation.get(30, TimeUnit.SECONDS)).isIn("ENABLED", "BLOCKED");
            assertThat(deactivation.get(30, TimeUnit.SECONDS)).isEqualTo("INACTIVE");
            assertThat(jdbc.queryForObject("SELECT lifecycle_status FROM products WHERE id=?", String.class, bytes(f.product()))).isEqualTo("INACTIVE");
            assertThat(mappings.evaluate(f.admin(), mapping.id(), "PROCUREMENT").configurationEligible()).isFalse();
        } finally {
            pool.shutdownNow();
            cleanup(f);
        }
    }

    @Test
    void mappingEnablementRacingWarehouseSuspensionNeverLeavesOrdinaryWorkEligible() throws Exception {
        Fixture f = fixture();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var mapping = tx(() -> mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Warehouse lifecycle race mapping")));
            CyclicBarrier start = new CyclicBarrier(2);
            Future<String> activation = pool.submit(() -> afterBarrier(start, () -> {
                try {
                    tx(() -> mappings.enable(f.admin(), mapping.id(), new ProductWarehouseMappingService.VersionedReason(0L, "Race activation")));
                    return "ENABLED";
                } catch (ResponseStatusException blocked) { return "BLOCKED"; }
            }));
            Future<String> suspension = pool.submit(() -> afterBarrier(start, () -> tx(() -> {
                warehouses.suspend(f.admin(), f.warehouse(), 0L, "TEMPORARY_OPERATIONAL", "Race warehouse suspension");
                return "SUSPENDED";
            })));
            assertThat(activation.get(30, TimeUnit.SECONDS)).isIn("ENABLED", "BLOCKED");
            assertThat(suspension.get(30, TimeUnit.SECONDS)).isEqualTo("SUSPENDED");
            assertThat(jdbc.queryForObject("SELECT lifecycle_status FROM warehouses WHERE id=?", String.class, bytes(f.warehouse()))).isEqualTo("SUSPENDED");
            assertThat(mappings.evaluate(f.admin(), mapping.id(), "PROCUREMENT").configurationEligible()).isFalse();
        } finally {
            pool.shutdownNow();
            cleanup(f);
        }
    }

    @Test
    void assignmentRevocationRacingMappingMutationEitherSerializesOrDeniesTheMutation() throws Exception {
        Fixture f = fixture();
        ScopedActor scoped = scopedInventoryManager(f);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var mapping = tx(() -> mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Authorization race mapping")));
            CyclicBarrier start = new CyclicBarrier(2);
            Future<String> mutation = pool.submit(() -> afterBarrier(start, () -> {
                try {
                    tx(() -> mappings.updateThresholds(scoped.principal(), mapping.id(),
                            new ProductWarehouseMappingService.ThresholdCommand("0", null, 0L, "Concurrent scoped mutation")));
                    return "UPDATED";
                } catch (AccessDeniedException denied) { return "DENIED"; }
            }));
            Future<Integer> revocation = pool.submit(() -> afterBarrier(start, () -> tx(() -> jdbc.update(
                    "UPDATE employee_role_assignments SET revoked_at=CURRENT_TIMESTAMP(6),revoked_by=?,version=version+1 WHERE id=? AND active_marker=1",
                    bytes(f.employee()), bytes(scoped.roleAssignment())))));
            String mutationResult = mutation.get(30, TimeUnit.SECONDS);
            assertThat(mutationResult).isIn("UPDATED", "DENIED");
            assertThat(revocation.get(30, TimeUnit.SECONDS)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT active_marker FROM employee_role_assignments WHERE id=?", Integer.class,
                    bytes(scoped.roleAssignment()))).isNull();
            java.math.BigDecimal threshold = jdbc.queryForObject("SELECT low_stock_threshold FROM product_warehouse_mappings WHERE id=?", java.math.BigDecimal.class,
                    bytes(mapping.id()));
            if (mutationResult.equals("UPDATED")) assertThat(threshold).isEqualByComparingTo("0");
            else assertThat(threshold).isNull();
        } finally {
            pool.shutdownNow();
            cleanup(f, scoped);
        }
    }

    private String createAfterBarrier(CyclicBarrier barrier, Fixture f) throws Exception {
        return afterBarrier(barrier, () -> {
            try {
                tx(() -> mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                        f.product(), f.warehouse(), "Concurrent duplicate mapping")));
                return "CREATED";
            } catch (ResponseStatusException conflict) { return "CONFLICT"; }
        });
    }

    private String thresholdAfterBarrier(CyclicBarrier barrier, Fixture f, UUID mapping, String threshold) throws Exception {
        return afterBarrier(barrier, () -> {
            try {
                tx(() -> mappings.updateThresholds(f.admin(), mapping,
                        new ProductWarehouseMappingService.ThresholdCommand(threshold, null, 0L, "Concurrent threshold update")));
                return "UPDATED";
            } catch (ResponseStatusException conflict) { return "CONFLICT"; }
        });
    }

    private static <T> T afterBarrier(CyclicBarrier barrier, Callable<T> work) throws Exception {
        barrier.await(20, TimeUnit.SECONDS);
        return work.call();
    }

    private <T> T tx(java.util.function.Supplier<T> work) {
        return new TransactionTemplate(transactions).execute(status -> work.get());
    }

    private Fixture fixture() {
        UUID employee = UUID.randomUUID(), session = UUID.randomUUID(), category = UUID.randomUUID();
        UUID product = UUID.randomUUID(), warehouse = UUID.randomUUID();
        String suffix = employee.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",
                bytes(employee), "MCR-" + suffix, employee + "@mapping-race.test", "Mapping race actor");
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",
                bytes(UUID.randomUUID()), bytes(employee));
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR,CURRENT_TIMESTAMP(6))",
                bytes(session), bytes(employee));
        jdbc.update("INSERT INTO categories(id,category_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",
                bytes(category), "MCR-" + suffix, "Mapping race category " + suffix);
        jdbc.update("INSERT INTO products(id,sku,product_name,category_id,base_unit_code,lifecycle_status) VALUES(?,?,?,?,'KG','ACTIVE')",
                bytes(product), "MCR-" + suffix, "Mapping race product " + suffix, bytes(category));
        jdbc.update("INSERT INTO warehouses(id,warehouse_code,name,warehouse_type,address_line_1,city,state,postal_code,lifecycle_status,ever_activated) VALUES(?,?,?,'BULK_STORAGE','1 Race Road','Pune','Maharashtra','411001','ACTIVE',TRUE)",
                bytes(warehouse), "MCR-" + suffix, "Mapping race warehouse " + suffix);
        Jwt admin = Jwt.withTokenValue("mapping-race-test").header("alg", "RS256").subject(employee.toString())
                .claim("sid", session.toString()).claim("authorization_version", 0L).build();
        return new Fixture(employee, session, category, product, warehouse, admin);
    }

    private ScopedActor scopedInventoryManager(Fixture f) {
        UUID employee = UUID.randomUUID(), session = UUID.randomUUID(), assignment = UUID.randomUUID(), role = UUID.randomUUID();
        String suffix = employee.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",
                bytes(employee), "MCS-" + suffix, employee + "@mapping-race.test", "Scoped mapping race actor");
        jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",
                bytes(assignment), bytes(employee), bytes(f.warehouse()));
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,'INVENTORY_MANAGER',?,?)",
                bytes(role), bytes(employee), bytes(assignment), bytes(f.warehouse()));
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR,CURRENT_TIMESTAMP(6))",
                bytes(session), bytes(employee));
        Jwt principal = Jwt.withTokenValue("mapping-scoped-race-test").header("alg", "RS256").subject(employee.toString())
                .claim("sid", session.toString()).claim("authorization_version", 0L).build();
        return new ScopedActor(employee, session, assignment, role, principal);
    }

    private void cleanup(Fixture f) { cleanup(f, null); }

    private void cleanup(Fixture f, ScopedActor scoped) {
        List<byte[]> mappingIds = jdbc.query("SELECT id FROM product_warehouse_mappings WHERE product_id=?", (rs, row) -> rs.getBytes(1), bytes(f.product()));
        for (byte[] mappingId : mappingIds) {
            jdbc.update("DELETE FROM business_audit_events WHERE resource_type='PRODUCT_WAREHOUSE_MAPPING' AND resource_id=?", mappingId);
            jdbc.update("DELETE FROM inventory_balances WHERE mapping_id=?", mappingId);
        }
        jdbc.update("DELETE FROM product_warehouse_mappings WHERE product_id=?", bytes(f.product()));
        jdbc.update("DELETE FROM business_audit_events WHERE resource_type='PRODUCT' AND resource_id=?", bytes(f.product()));
        jdbc.update("DELETE FROM warehouse_history WHERE warehouse_id=?", bytes(f.warehouse()));
        jdbc.update("DELETE FROM business_audit_events WHERE resource_type='WAREHOUSE' AND resource_id=?", bytes(f.warehouse()));
        jdbc.update("DELETE FROM products WHERE id=?", bytes(f.product()));
        jdbc.update("DELETE FROM categories WHERE name LIKE 'Mapping race category %'");
        if (scoped != null) {
            jdbc.update("DELETE FROM employee_role_assignments WHERE id=?", bytes(scoped.roleAssignment()));
            jdbc.update("DELETE FROM employee_warehouse_assignments WHERE id=?", bytes(scoped.assignment()));
            jdbc.update("DELETE FROM authentication_sessions WHERE id=?", bytes(scoped.session()));
            jdbc.update("DELETE FROM employees WHERE id=?", bytes(scoped.employee()));
        }
        jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id=?", bytes(f.employee()));
        jdbc.update("DELETE FROM authentication_sessions WHERE employee_id=?", bytes(f.employee()));
        jdbc.update("DELETE FROM employees WHERE id=?", bytes(f.employee()));
        jdbc.update("DELETE FROM warehouses WHERE id=?", bytes(f.warehouse()));
    }

    private static byte[] bytes(UUID value) {
        return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
    }

    private record Fixture(UUID employee, UUID session, UUID category, UUID product, UUID warehouse, Jwt admin) { }
    private record ScopedActor(UUID employee, UUID session, UUID assignment, UUID roleAssignment, Jwt principal) { }
}
