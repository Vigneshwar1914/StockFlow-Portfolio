package com.stockflow.catalogue;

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class ProductAuditRollbackIT {
    @Autowired ProductCatalogueService products;
    @Autowired ProductCommercialService commercial;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean BusinessAuditService businessAudit;

    @Test
    void productCreationRollsBackWhenBusinessAuditCannotBeRecorded() {
        UUID employee = UUID.randomUUID();
        String suffix = employee.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id, employee_code, email, first_name, lifecycle_status) VALUES (?,?,?,?,'ACTIVE')",
                bytes(employee), "SF-" + suffix, employee + "@stockflow.test", "Product audit rollback");
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES (?,?,'SUPER_ADMIN')",
                bytes(UUID.randomUUID()), bytes(employee));
        UUID session = UUID.randomUUID();
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at) VALUES (?,?,0,CURRENT_TIMESTAMP(6) + INTERVAL 8 HOUR)",
                bytes(session), bytes(employee));
        Jwt admin = Jwt.withTokenValue("test-principal").header("alg", "RS256").subject(employee.toString())
                .claim("sid", session.toString()).claim("authorization_version", 0L).build();
        int before = jdbc.queryForObject("SELECT COUNT(*) FROM products", Integer.class);
        doThrow(new DataAccessResourceFailureException("audit unavailable"))
                .when(businessAudit).recordProductChange(any(), anyString(), any(), any(), any(), any(), any());

        assertThatThrownBy(() -> products.create(admin, new ProductCatalogueService.CreateProduct(null,
                "Must roll back " + suffix, null, null, null, null, null, null)))
                .isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM products", Integer.class)).isEqualTo(before);
    }

    @Test
    void priceAndHistoryRollbackWhenMandatoryBusinessAuditFails() {
        UUID employee = UUID.randomUUID();
        String suffix = employee.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id, employee_code, email, first_name, lifecycle_status) VALUES (?,?,?,?,'ACTIVE')",
                bytes(employee), "SF-" + suffix, employee + "@stockflow.test", "Price audit rollback");
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES (?,?,'SUPER_ADMIN')",
                bytes(UUID.randomUUID()), bytes(employee));
        UUID session = UUID.randomUUID();
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at) VALUES (?,?,0,CURRENT_TIMESTAMP(6) + INTERVAL 8 HOUR)", bytes(session), bytes(employee));
        Jwt admin = Jwt.withTokenValue("test-principal").header("alg", "RS256").subject(employee.toString()).claim("sid", session.toString()).claim("authorization_version", 0L).build();
        UUID product = UUID.randomUUID();
        jdbc.update("INSERT INTO products(id,sku,product_name,lifecycle_status) VALUES (?,?,?,'DRAFT')", bytes(product), "AUDIT-" + suffix, "Audit rollback product");
        doThrow(new DataAccessResourceFailureException("audit unavailable"))
                .when(businessAudit).recordProductChange(any(), anyString(), any(), any(), any(), any(), any());

        assertThatThrownBy(() -> commercial.setPrice(admin, product,
                new ProductCommercialService.PriceCommand("23.45", 0L, "Rollback on audit error"), "PURCHASE_REFERENCE_COST"))
                .isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(jdbc.queryForObject("SELECT purchase_reference_cost FROM products WHERE id=?", java.math.BigDecimal.class, bytes(product))).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_price_history WHERE product_id=?", Integer.class, bytes(product))).isZero();
    }

    @Test
    void barcodeAndConfigurationHistoryRollBackWhenMandatoryBusinessAuditFails() {
        UUID employee = UUID.randomUUID();
        String suffix = employee.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id, employee_code, email, first_name, lifecycle_status) VALUES (?,?,?,?,'ACTIVE')",
                bytes(employee), "SF-" + suffix, employee + "@stockflow.test", "Barcode audit rollback");
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES (?,?,'SUPER_ADMIN')",
                bytes(UUID.randomUUID()), bytes(employee));
        UUID session = UUID.randomUUID();
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at) VALUES (?,?,0,CURRENT_TIMESTAMP(6) + INTERVAL 8 HOUR)", bytes(session), bytes(employee));
        Jwt admin = Jwt.withTokenValue("test-principal").header("alg", "RS256").subject(employee.toString()).claim("sid", session.toString()).claim("authorization_version", 0L).build();
        UUID product = UUID.randomUUID();
        jdbc.update("INSERT INTO products(id,sku,product_name,lifecycle_status) VALUES (?,?,?,'DRAFT')", bytes(product), "BARCODE-AUDIT-" + suffix, "Barcode rollback product");
        doThrow(new DataAccessResourceFailureException("audit unavailable"))
                .when(businessAudit).recordProductChange(any(), anyString(), any(), any(), any(), any(), any());

        String gtin = testGtin(product);
        assertThatThrownBy(() -> commercial.setBarcode(admin, product,
                new ProductCommercialService.BarcodeCommand("GTIN", gtin, 0L, "Rollback barcode change")))
                .isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(jdbc.queryForObject("SELECT primary_barcode FROM products WHERE id=?", String.class, bytes(product))).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_configuration_history WHERE product_id=?", Integer.class, bytes(product))).isZero();
    }

    private static byte[] bytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits())
                .putLong(id.getLeastSignificantBits()).array();
    }

    private static String testGtin(UUID id) {
        String data = String.format(java.util.Locale.ROOT, "%012d", Math.floorMod(id.getLeastSignificantBits(), 1_000_000_000_000L));
        int sum = 0;
        for (int i = data.length() - 1, weight = 3; i >= 0; i--, weight = 4 - weight)
            sum += (data.charAt(i) - '0') * weight;
        return data + ((10 - sum % 10) % 10);
    }
}
