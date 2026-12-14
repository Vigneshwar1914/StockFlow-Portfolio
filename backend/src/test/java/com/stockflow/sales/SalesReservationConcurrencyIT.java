package com.stockflow.sales;

import static org.assertj.core.api.Assertions.assertThat;

import com.stockflow.platform.database.TestDatabaseGuard;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class SalesReservationConcurrencyIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired SalesOrderService orders;

    @Test
    void simultaneousSubmissionsCannotReserveTheSameSellableUnits() throws Exception {
        cleanInterruptedTestFixtures();
        Fixture f = fixture();
        try {
            var first =
                    orders.create(
                            f.actor,
                            new SalesOrderService.Create(
                                    f.customer,
                                    f.warehouse,
                                    UUID.randomUUID(),
                                    List.of(
                                            new SalesOrderService.LineInput(
                                                    f.product,
                                                    "KG",
                                                    new BigDecimal("7"),
                                                    BigDecimal.ZERO)),
                                    "Concurrent reserve one"));
            var second =
                    orders.create(
                            f.actor,
                            new SalesOrderService.Create(
                                    f.customer,
                                    f.warehouse,
                                    UUID.randomUUID(),
                                    List.of(
                                            new SalesOrderService.LineInput(
                                                    f.product,
                                                    "KG",
                                                    new BigDecimal("7"),
                                                    BigDecimal.ZERO)),
                                    "Concurrent reserve two"));
            CyclicBarrier barrier = new CyclicBarrier(2);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var firstResult =
                        pool.submit(() -> submit(barrier, f.actor, first.id(), first.version()));
                var secondResult =
                        pool.submit(() -> submit(barrier, f.actor, second.id(), second.version()));
                assertThat(
                                List.of(
                                        firstResult.get(45, TimeUnit.SECONDS),
                                        secondResult.get(45, TimeUnit.SECONDS)))
                        .containsExactlyInAnyOrder("SUBMITTED", "CONFLICT");
            }
            assertThat(
                            jdbc.queryForObject(
                                    """
                                    SELECT COALESCE(SUM(reserved_quantity-dispatched_quantity-released_quantity),0)
                                    FROM inventory_reservations
                                    WHERE mapping_id=?
                                    AND status='ACTIVE'\
                                    """,
                                    BigDecimal.class,
                                    b(f.mapping)))
                    .isEqualByComparingTo("7");
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT sellable_quantity FROM inventory_balances WHERE"
                                            + " mapping_id=?",
                                    BigDecimal.class,
                                    b(f.mapping)))
                    .isEqualByComparingTo("10");
        } finally {
            cleanup(f);
        }
    }

    private String submit(CyclicBarrier barrier, Jwt principal, UUID id, long version) {
        try {
            barrier.await(15, TimeUnit.SECONDS);
            orders.submit(principal, id, version, "Concurrent stock reservation");
            return "SUBMITTED";
        } catch (ResponseStatusException expected) {
            return "CONFLICT";
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void cleanInterruptedTestFixtures() {
        var employees =
                jdbc.query(
                        "SELECT id FROM employees WHERE employee_code LIKE 'SC-%'",
                        (r, n) -> r.getBytes(1));
        for (byte[] employee : employees) {
            jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id=?", employee);
            jdbc.update("DELETE FROM employee_global_grants WHERE employee_id=?", employee);
            jdbc.update("DELETE FROM authentication_sessions WHERE employee_id=?", employee);
            jdbc.update("DELETE FROM employee_warehouse_assignments WHERE employee_id=?", employee);
        }
        jdbc.update("DELETE FROM warehouses WHERE warehouse_code LIKE 'SRC-%'");
        jdbc.update("DELETE FROM employees WHERE employee_code LIKE 'SC-%'");
    }

    private Fixture fixture() {
        UUID warehouse = UUID.randomUUID(),
                category = UUID.randomUUID(),
                product = UUID.randomUUID(),
                mapping = UUID.randomUUID(),
                customer = UUID.randomUUID(),
                employee = UUID.randomUUID(),
                session = UUID.randomUUID(),
                assignment = UUID.randomUUID();
        String suffix =
                UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
        jdbc.update(
                """
                INSERT INTO warehouses(id, warehouse_code, name, warehouse_type, address_line_1, city, state,
                    postal_code, lifecycle_status, ever_activated) VALUES(?, ?, ?,'BULK_STORAGE','1 Race Road','Pune','Maharashtra','411001','ACTIVE',
                    TRUE)\
                """,
                b(warehouse),
                "SRC-" + suffix,
                "Reservation race warehouse");
        jdbc.update(
                "INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status)"
                        + " VALUES(?,?,?,?,'ACTIVE')",
                b(employee),
                "SC-" + suffix,
                employee + "@sales-race.test",
                "Sales race test");
        jdbc.update(
                "INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id)"
                        + " VALUES(?,?,?)",
                b(assignment),
                b(employee),
                b(warehouse));
        jdbc.update(
                """
                INSERT INTO employee_role_assignments(id, employee_id, role_code, warehouse_assignment_id,
                    warehouse_id) VALUES(?, ?,'SALES_MANAGER', ?, ?)\
                """,
                b(UUID.randomUUID()),
                b(employee),
                b(assignment),
                b(warehouse));
        jdbc.update(
                "INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by)"
                        + " VALUES(?,?,'SALES_MANAGER',?)",
                b(UUID.randomUUID()),
                b(employee),
                b(employee));
        jdbc.update(
                """
                INSERT INTO authentication_sessions(id, employee_id, authorization_version, absolute_expires_at,
                    last_reauthenticated_at) VALUES(?, ?,0, CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,
                    CURRENT_TIMESTAMP(6))\
                """,
                b(session),
                b(employee));
        jdbc.update(
                "INSERT INTO categories(id,category_code,name,lifecycle_status)"
                        + " VALUES(?,?,?,'ACTIVE')",
                b(category),
                "SRC-" + suffix,
                "Reservation race category");
        jdbc.update(
                """
                INSERT INTO products(id, sku, product_name, category_id, base_unit_code, lifecycle_status,
                    standard_selling_price, tax_treatment, gst_rate, hsn_code) VALUES(?, ?, ?,
                    ?,'KG','ACTIVE',10,'TAXABLE',18,'1234')\
                """,
                b(product),
                "SRC-" + suffix,
                "Reservation race product",
                b(category));
        jdbc.update(
                """
                INSERT INTO product_warehouse_mappings(id, product_id, warehouse_id, lifecycle_status,
                    lifecycle_reason, created_by, updated_by) VALUES(?, ?, ?,'ENABLED','Concurrent reservation fixture',
                    ?, ?)\
                """,
                b(mapping),
                b(product),
                b(warehouse),
                b(employee),
                b(employee));
        jdbc.update(
                """
                INSERT INTO inventory_balances(id, mapping_id, sellable_quantity, valuation_status,
                    carrying_value, next_posting_sequence) VALUES(?, ?,10,'VALUED',100,1)\
                """,
                b(UUID.randomUUID()),
                b(mapping));
        jdbc.update(
                """
                INSERT INTO customers(id, customer_code, legal_name, billing_line1, billing_city, billing_state,
                    billing_postal_code, shipping_line1, shipping_city, shipping_state, shipping_postal_code,
                    lifecycle_status, created_by, created_at) VALUES(?, ?, ?,'1 Billing Road','Pune','Maharashtra','411001','2 Shipping Road','Pune','Maharashtra','411001','ACTIVE',
                    ?, CURRENT_TIMESTAMP(6))\
                """,
                b(customer),
                "CUS-" + suffix,
                "Reservation race customer",
                b(employee));
        Jwt actor =
                Jwt.withTokenValue("sales-race-test")
                        .header("alg", "RS256")
                        .subject(employee.toString())
                        .claim("sid", session.toString())
                        .claim("authorization_version", 0L)
                        .build();
        return new Fixture(
                warehouse, category, product, mapping, customer, employee, session, actor);
    }

    private void cleanup(Fixture f) {
        var ordersForActor =
                jdbc.query(
                        "SELECT id FROM sales_orders WHERE created_by=?",
                        (r, n) -> r.getBytes(1),
                        b(f.employee));
        for (byte[] id : ordersForActor) {
            jdbc.update("DELETE FROM inventory_reservations WHERE sales_order_id=?", id);
            jdbc.update("DELETE FROM sales_order_lines WHERE sales_order_id=?", id);
        }
        jdbc.update("DELETE FROM business_audit_events WHERE actor_employee_id=?", b(f.employee));
        jdbc.update("DELETE FROM sales_orders WHERE created_by=?", b(f.employee));
        jdbc.update("DELETE FROM customers WHERE id=?", b(f.customer));
        jdbc.update("DELETE FROM inventory_balances WHERE mapping_id=?", b(f.mapping));
        jdbc.update("DELETE FROM product_warehouse_mappings WHERE id=?", b(f.mapping));
        jdbc.update("DELETE FROM products WHERE id=?", b(f.product));
        jdbc.update("DELETE FROM categories WHERE id=?", b(f.category));
        jdbc.update("DELETE FROM authentication_sessions WHERE employee_id=?", b(f.employee));
        jdbc.update("DELETE FROM employee_global_grants WHERE employee_id=?", b(f.employee));
        jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id=?", b(f.employee));
        jdbc.update(
                "DELETE FROM employee_warehouse_assignments WHERE employee_id=?", b(f.employee));
        jdbc.update("DELETE FROM warehouses WHERE id=?", b(f.warehouse));
        jdbc.update("DELETE FROM employees WHERE id=?", b(f.employee));
    }

    private static byte[] b(UUID id) {
        return ByteBuffer.allocate(16)
                .putLong(id.getMostSignificantBits())
                .putLong(id.getLeastSignificantBits())
                .array();
    }

    private record Fixture(
            UUID warehouse,
            UUID category,
            UUID product,
            UUID mapping,
            UUID customer,
            UUID employee,
            UUID session,
            Jwt actor) {}
}
