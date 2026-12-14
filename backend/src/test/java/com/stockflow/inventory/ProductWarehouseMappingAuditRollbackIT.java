package com.stockflow.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import com.stockflow.platform.audit.BusinessAuditService;
import com.stockflow.platform.database.TestDatabaseGuard;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.nio.ByteBuffer;
import java.util.UUID;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class ProductWarehouseMappingAuditRollbackIT {
    @Autowired ProductWarehouseMappingService mappings;
    @Autowired InventoryPostingService postings;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean BusinessAuditService audit;
    @MockitoBean InventoryPostingAvailability postingAvailability;

    @Test
    void mappingCreationRollsBackWhenMandatoryBusinessAuditFails() {
        Fixture f = fixture();
        try {
            doThrow(new DataAccessResourceFailureException("audit unavailable"))
                    .when(audit)
                    .recordProductWarehouseMappingChange(
                            any(), anyString(), any(), eq("MAPPING_CREATED"), any(), any(), any());
            assertThatThrownBy(
                            () ->
                                    mappings.create(
                                            f.admin(),
                                            new ProductWarehouseMappingService.CreateMapping(
                                                    f.product(),
                                                    f.warehouse(),
                                                    "Rollback on audit failure")))
                    .isInstanceOf(DataAccessResourceFailureException.class);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM product_warehouse_mappings WHERE"
                                            + " product_id=? AND warehouse_id=?",
                                    Integer.class,
                                    bytes(f.product()),
                                    bytes(f.warehouse())))
                    .isZero();
            assertThat(
                            jdbc.queryForObject(
                                    """
                                    SELECT COUNT(*)
                                    FROM inventory_balances b
                                    JOIN product_warehouse_mappings m ON m.id=b.mapping_id
                                    WHERE m.product_id=?\
                                    """,
                                    Integer.class,
                                    bytes(f.product())))
                    .isZero();
        } finally {
            cleanup(f);
        }
    }

    @Test
    void postingRollsBackBalanceAndImmutableLedgerWhenMandatoryAuditFails() {
        Fixture f = fixture();
        UUID source = UUID.randomUUID();
        UUID supplier = UUID.randomUUID(), order = UUID.randomUUID(), receipt = UUID.randomUUID();
        UUID mappingId = null;
        try {
            when(postingAvailability.enabled(InventoryPostingService.MovementType.RECEIPT))
                    .thenReturn(true);
            var mapping =
                    mappings.create(
                            f.admin(),
                            new ProductWarehouseMappingService.CreateMapping(
                                    f.product(), f.warehouse(), "Posting audit fixture"));
            mappingId = mapping.id();
            mapping =
                    mappings.enable(
                            f.admin(),
                            mapping.id(),
                            new ProductWarehouseMappingService.VersionedReason(
                                    mapping.version(), "Enable posting audit fixture"));
            jdbc.update(
                    """
                    INSERT INTO suppliers(id, supplier_code, legal_name, supplier_type, gst_registration_status,
                        lifecycle_status) VALUES(?, ?,'Rollback receipt supplier','DISTRIBUTOR','UNREGISTERED','ACTIVE')\
                    """,
                    bytes(supplier),
                    "SUP-" + Long.toUnsignedString(UUID.randomUUID().getMostSignificantBits()));
            jdbc.update(
                    """
                    INSERT INTO purchase_orders(id, order_number, idempotency_key, supplier_id, warehouse_id,
                        status, expected_delivery_date, net_total, tax_total, order_total, created_by, reason,
                        created_at) VALUES(?, ?, ?, ?, ?,'DRAFT', CURRENT_DATE,0,0,0, ?,'Rollback fixture',
                        CURRENT_TIMESTAMP(6))\
                    """,
                    bytes(order),
                    "PO-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                    bytes(UUID.randomUUID()),
                    bytes(supplier),
                    bytes(f.warehouse()),
                    bytes(f.employee()));
            jdbc.update(
                    """
                    INSERT INTO goods_receipts(id, receipt_number, purchase_order_id, warehouse_id, idempotency_key,
                        request_fingerprint, status, received_by, reason, correlation_id, received_at) VALUES(?, ?, ?,
                        ?, ?, ?,'POSTED', ?,'Rollback fixture', ?, CURRENT_TIMESTAMP(6))\
                    """,
                    bytes(receipt),
                    "GRN-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                    bytes(order),
                    bytes(f.warehouse()),
                    bytes(UUID.randomUUID()),
                    "0".repeat(64),
                    bytes(f.employee()),
                    bytes(UUID.randomUUID()));
            jdbc.update(
                    "INSERT INTO inventory_source_documents(id,document_type,document_id)"
                            + " VALUES(?,'GOODS_RECEIPT',?)",
                    bytes(source),
                    bytes(receipt));
            doThrow(new DataAccessResourceFailureException("audit unavailable"))
                    .when(audit)
                    .recordInventoryMovement(
                            any(), anyString(), any(), any(), any(), anyString(), any());

            UUID finalMappingId = mapping.id();
            assertThatThrownBy(
                            () ->
                                    postings.post(
                                            f.admin(),
                                            new InventoryPostingService.PostingCommand(
                                                    finalMappingId,
                                                    f.warehouse(),
                                                    UUID.randomUUID(),
                                                    source,
                                                    InventoryPostingService.MovementType.RECEIPT,
                                                    0L,
                                                    new java.math.BigDecimal("4"),
                                                    java.math.BigDecimal.ZERO,
                                                    java.math.BigDecimal.ZERO,
                                                    null,
                                                    UUID.randomUUID(),
                                                    null,
                                                    "Audit rollback fixture")))
                    .isInstanceOf(DataAccessResourceFailureException.class);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT physical_quantity FROM inventory_balances WHERE"
                                            + " mapping_id=?",
                                    java.math.BigDecimal.class,
                                    bytes(finalMappingId)))
                    .isEqualByComparingTo("0");
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM stock_movements WHERE mapping_id=?",
                                    Integer.class,
                                    bytes(finalMappingId)))
                    .isZero();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT next_posting_sequence FROM inventory_balances WHERE"
                                            + " mapping_id=?",
                                    Long.class,
                                    bytes(finalMappingId)))
                    .isEqualTo(1L);
        } finally {
            if (mappingId != null) {
                jdbc.update("DELETE FROM stock_movements WHERE mapping_id=?", bytes(mappingId));
                jdbc.update("DELETE FROM inventory_balances WHERE mapping_id=?", bytes(mappingId));
                jdbc.update("DELETE FROM product_warehouse_mappings WHERE id=?", bytes(mappingId));
            }
            jdbc.update("DELETE FROM inventory_source_documents WHERE id=?", bytes(source));
            jdbc.update("DELETE FROM goods_receipts WHERE id=?", bytes(receipt));
            jdbc.update("DELETE FROM purchase_orders WHERE id=?", bytes(order));
            jdbc.update("DELETE FROM suppliers WHERE id=?", bytes(supplier));
            cleanup(f);
        }
    }

    private Fixture fixture() {
        UUID employee = UUID.randomUUID(),
                session = UUID.randomUUID(),
                category = UUID.randomUUID();
        UUID product = UUID.randomUUID(), warehouse = UUID.randomUUID();
        String suffix = employee.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update(
                "INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status)"
                        + " VALUES(?,?,?,?,'ACTIVE')",
                bytes(employee),
                "MBA-" + suffix,
                employee + "@mapping-audit.test",
                "Mapping audit test");
        jdbc.update(
                "INSERT INTO employee_role_assignments(id,employee_id,role_code)"
                        + " VALUES(?,?,'SUPER_ADMIN')",
                bytes(UUID.randomUUID()),
                bytes(employee));
        jdbc.update(
                """
                INSERT INTO authentication_sessions(id, employee_id, authorization_version, absolute_expires_at,
                    last_reauthenticated_at) VALUES(?, ?,0, CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR,
                    CURRENT_TIMESTAMP(6))\
                """,
                bytes(session),
                bytes(employee));
        jdbc.update(
                "INSERT INTO categories(id,category_code,name,lifecycle_status)"
                        + " VALUES(?,?,?,'ACTIVE')",
                bytes(category),
                "MBA-" + suffix,
                "Mapping audit category " + suffix);
        jdbc.update(
                """
                INSERT INTO products(id, sku, product_name, category_id, base_unit_code,
                    lifecycle_status) VALUES(?, ?, ?, ?,'KG','ACTIVE')\
                """,
                bytes(product),
                "MBA-" + suffix,
                "Mapping audit product " + suffix,
                bytes(category));
        jdbc.update(
                """
                INSERT INTO warehouses(id, warehouse_code, name, warehouse_type, address_line_1, city, state,
                    postal_code, lifecycle_status, ever_activated) VALUES(?, ?, ?,'BULK_STORAGE','1 Audit Road','Pune','Maharashtra','411001','ACTIVE',
                    TRUE)\
                """,
                bytes(warehouse),
                "MBA-" + suffix,
                "Mapping audit warehouse " + suffix);
        Jwt admin =
                Jwt.withTokenValue("mapping-audit-test")
                        .header("alg", "RS256")
                        .subject(employee.toString())
                        .claim("sid", session.toString())
                        .claim("authorization_version", 0L)
                        .build();
        return new Fixture(employee, session, category, product, warehouse, admin);
    }

    private void cleanup(Fixture f) {
        jdbc.update(
                "DELETE FROM product_warehouse_mappings WHERE product_id=?", bytes(f.product()));
        jdbc.update("DELETE FROM products WHERE id=?", bytes(f.product()));
        jdbc.update("DELETE FROM categories WHERE id=?", bytes(f.category()));
        jdbc.update("DELETE FROM warehouses WHERE id=?", bytes(f.warehouse()));
        jdbc.update(
                "DELETE FROM employee_role_assignments WHERE employee_id=?", bytes(f.employee()));
        jdbc.update("DELETE FROM authentication_sessions WHERE id=?", bytes(f.session()));
        jdbc.update("DELETE FROM employees WHERE id=?", bytes(f.employee()));
    }

    private static byte[] bytes(UUID value) {
        return ByteBuffer.allocate(16)
                .putLong(value.getMostSignificantBits())
                .putLong(value.getLeastSignificantBits())
                .array();
    }

    private record Fixture(
            UUID employee, UUID session, UUID category, UUID product, UUID warehouse, Jwt admin) {}
}
