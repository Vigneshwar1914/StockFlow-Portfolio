package com.stockflow.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.stockflow.platform.database.TestDatabaseGuard;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class InventoryPostingConcurrencyIT {
    @Autowired InventoryPostingService postings;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean InventoryPostingAvailability postingAvailability;

    @Test
    void competingPostsWithSameBalanceVersionCannotLoseAnUpdate() throws Exception {
        Fixture fixture = fixture();
        when(postingAvailability.enabled(any())).thenReturn(true);
        try (var pool = Executors.newFixedThreadPool(2)) {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            var first = pool.submit(() -> post(fixture, ready, start));
            var second = pool.submit(() -> post(fixture, ready, start));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            boolean firstPosted = first.get(30, TimeUnit.SECONDS);
            boolean secondPosted = second.get(30, TimeUnit.SECONDS);

            assertThat(
                            java.util.List.of(firstPosted, secondPosted).stream()
                                    .filter(Boolean::booleanValue)
                                    .count())
                    .isEqualTo(1);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT sellable_quantity FROM inventory_balances WHERE"
                                            + " mapping_id=?",
                                    BigDecimal.class,
                                    bytes(fixture.mappingId())))
                    .isEqualByComparingTo("1");
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM stock_movements WHERE mapping_id=?",
                                    Integer.class,
                                    bytes(fixture.mappingId())))
                    .isEqualTo(1);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT next_posting_sequence FROM inventory_balances WHERE"
                                            + " mapping_id=?",
                                    Long.class,
                                    bytes(fixture.mappingId())))
                    .isEqualTo(2L);
        } finally {
            cleanup(fixture);
        }
    }

    private boolean post(Fixture fixture, CountDownLatch ready, CountDownLatch start)
            throws Exception {
        ready.countDown();
        if (!start.await(10, TimeUnit.SECONDS))
            throw new IllegalStateException("Concurrent posting start was not released.");
        try {
            postings.post(
                    fixture.admin(),
                    new InventoryPostingService.PostingCommand(
                            fixture.mappingId(),
                            fixture.warehouseId(),
                            UUID.randomUUID(),
                            fixture.sourceId(),
                            InventoryPostingService.MovementType.RECEIPT,
                            0L,
                            BigDecimal.ONE,
                            BigDecimal.ZERO,
                            BigDecimal.ZERO,
                            null,
                            UUID.randomUUID(),
                            null,
                            "Concurrent test fixture"));
            return true;
        } catch (ResponseStatusException stale) {
            if (stale.getStatusCode().value() != 409) throw stale;
            return false;
        }
    }

    private Fixture fixture() {
        UUID actor = UUID.randomUUID(), session = UUID.randomUUID(), category = UUID.randomUUID();
        UUID product = UUID.randomUUID(),
                warehouse = UUID.randomUUID(),
                mapping = UUID.randomUUID();
        UUID balance = UUID.randomUUID(),
                source = UUID.randomUUID(),
                supplier = UUID.randomUUID(),
                order = UUID.randomUUID(),
                receipt = UUID.randomUUID();
        String suffix = actor.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update(
                "INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status)"
                        + " VALUES(?,?,?,?,'ACTIVE')",
                bytes(actor),
                "POST-" + suffix,
                actor + "@posting-concurrency.test",
                "Posting concurrency test");
        jdbc.update(
                "INSERT INTO employee_role_assignments(id,employee_id,role_code)"
                        + " VALUES(?,?,'SUPER_ADMIN')",
                bytes(UUID.randomUUID()),
                bytes(actor));
        jdbc.update(
                """
                INSERT INTO authentication_sessions(id, employee_id, authorization_version, absolute_expires_at,
                    last_reauthenticated_at) VALUES(?, ?,0, CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR,
                    CURRENT_TIMESTAMP(6))\
                """,
                bytes(session),
                bytes(actor));
        jdbc.update(
                "INSERT INTO categories(id,category_code,name,lifecycle_status)"
                        + " VALUES(?,?,?,'ACTIVE')",
                bytes(category),
                "POST-" + suffix,
                "Posting category " + suffix);
        jdbc.update(
                """
                INSERT INTO products(id, sku, product_name, category_id, base_unit_code,
                    lifecycle_status) VALUES(?, ?, ?, ?,'KG','ACTIVE')\
                """,
                bytes(product),
                "POST-" + suffix,
                "Posting product " + suffix,
                bytes(category));
        jdbc.update(
                """
                INSERT INTO warehouses(id, warehouse_code, name, warehouse_type, address_line_1, city, state,
                    postal_code, lifecycle_status, ever_activated) VALUES(?, ?, ?,'BULK_STORAGE','1 Posting Road','Pune','Maharashtra','411001','ACTIVE',
                    TRUE)\
                """,
                bytes(warehouse),
                "POST-" + suffix,
                "Posting warehouse " + suffix);
        jdbc.update(
                """
                INSERT INTO product_warehouse_mappings(id, product_id, warehouse_id, lifecycle_status,
                    lifecycle_reason, created_by, updated_by) VALUES(?, ?, ?,'ENABLED','Concurrency fixture', ?,
                    ?)\
                """,
                bytes(mapping),
                bytes(product),
                bytes(warehouse),
                bytes(actor),
                bytes(actor));
        jdbc.update(
                "INSERT INTO inventory_balances(id,mapping_id) VALUES(?,?)",
                bytes(balance),
                bytes(mapping));
        jdbc.update(
                """
                INSERT INTO suppliers(id, supplier_code, legal_name, supplier_type, gst_registration_status,
                    lifecycle_status) VALUES(?, ?,'Concurrency fixture supplier','DISTRIBUTOR','UNREGISTERED','ACTIVE')\
                """,
                bytes(supplier),
                "SUP-" + Long.toUnsignedString(UUID.randomUUID().getMostSignificantBits()));
        jdbc.update(
                """
                INSERT INTO purchase_orders(id, order_number, idempotency_key, supplier_id, warehouse_id,
                    status, expected_delivery_date, net_total, tax_total, order_total, created_by, reason,
                    created_at) VALUES(?, ?, ?, ?, ?,'DRAFT', CURRENT_DATE,0,0,0, ?,'Concurrency fixture',
                    CURRENT_TIMESTAMP(6))\
                """,
                bytes(order),
                "PO-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                bytes(UUID.randomUUID()),
                bytes(supplier),
                bytes(warehouse),
                bytes(actor));
        jdbc.update(
                """
                INSERT INTO goods_receipts(id, receipt_number, purchase_order_id, warehouse_id, idempotency_key,
                    request_fingerprint, status, received_by, reason, correlation_id, received_at) VALUES(?, ?, ?,
                    ?, ?, ?,'POSTED', ?,'Concurrency fixture', ?, CURRENT_TIMESTAMP(6))\
                """,
                bytes(receipt),
                "GRN-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                bytes(order),
                bytes(warehouse),
                bytes(UUID.randomUUID()),
                "0".repeat(64),
                bytes(actor),
                bytes(UUID.randomUUID()));
        jdbc.update(
                "INSERT INTO inventory_source_documents(id,document_type,document_id)"
                        + " VALUES(?,'GOODS_RECEIPT',?)",
                bytes(source),
                bytes(receipt));
        Jwt admin =
                Jwt.withTokenValue("posting-concurrency")
                        .header("alg", "RS256")
                        .subject(actor.toString())
                        .claim("sid", session.toString())
                        .claim("authorization_version", 0L)
                        .build();
        return new Fixture(
                actor, session, category, product, warehouse, mapping, source, supplier, order,
                receipt, admin);
    }

    private void cleanup(Fixture fixture) {
        jdbc.update(
                "DELETE FROM business_audit_events WHERE actor_employee_id=?",
                bytes(fixture.actor()));
        jdbc.update("DELETE FROM stock_movements WHERE mapping_id=?", bytes(fixture.mappingId()));
        jdbc.update("DELETE FROM inventory_source_documents WHERE id=?", bytes(fixture.sourceId()));
        jdbc.update("DELETE FROM goods_receipts WHERE id=?", bytes(fixture.receiptId()));
        jdbc.update("DELETE FROM purchase_orders WHERE id=?", bytes(fixture.orderId()));
        jdbc.update("DELETE FROM suppliers WHERE id=?", bytes(fixture.supplierId()));
        jdbc.update(
                "DELETE FROM inventory_balances WHERE mapping_id=?", bytes(fixture.mappingId()));
        jdbc.update(
                "DELETE FROM product_warehouse_mappings WHERE id=?", bytes(fixture.mappingId()));
        jdbc.update("DELETE FROM products WHERE id=?", bytes(fixture.productId()));
        jdbc.update("DELETE FROM categories WHERE id=?", bytes(fixture.categoryId()));
        jdbc.update("DELETE FROM warehouses WHERE id=?", bytes(fixture.warehouseId()));
        jdbc.update(
                "DELETE FROM employee_role_assignments WHERE employee_id=?",
                bytes(fixture.actor()));
        jdbc.update("DELETE FROM authentication_sessions WHERE id=?", bytes(fixture.sessionId()));
        jdbc.update("DELETE FROM employees WHERE id=?", bytes(fixture.actor()));
    }

    private static byte[] bytes(UUID value) {
        return ByteBuffer.allocate(16)
                .putLong(value.getMostSignificantBits())
                .putLong(value.getLeastSignificantBits())
                .array();
    }

    private record Fixture(
            UUID actor,
            UUID sessionId,
            UUID categoryId,
            UUID productId,
            UUID warehouseId,
            UUID mappingId,
            UUID sourceId,
            UUID supplierId,
            UUID orderId,
            UUID receiptId,
            Jwt admin) {}
}
