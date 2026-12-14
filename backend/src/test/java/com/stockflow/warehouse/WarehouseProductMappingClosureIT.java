package com.stockflow.warehouse;

import com.stockflow.inventory.ProductWarehouseMappingService;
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
import org.springframework.web.server.ResponseStatusException;

import java.nio.ByteBuffer;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class WarehouseProductMappingClosureIT {
    @Autowired WarehouseService warehouses;
    @Autowired ProductWarehouseMappingService mappings;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void warehouseCannotCloseUntilEveryRetainedProductMappingIsDisabled() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            try {
                Fixture f = fixture();
                var mapping = mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                        f.product(), f.warehouse(), "Initial warehouse assortment"));
                var closing = warehouses.beginClosure(f.admin(), f.warehouse(), 0L, "Close test warehouse");
                assertThat(warehouses.closureEligibility(f.admin(), f.warehouse()).blockers())
                        .contains("PRODUCT_MAPPINGS_NOT_DISABLED");
                assertThatThrownBy(() -> warehouses.close(f.admin(), f.warehouse(), closing.version(), "Close test warehouse"))
                        .isInstanceOf(ResponseStatusException.class)
                        .hasMessageContaining("product mapping");

                mappings.disable(f.admin(), mapping.id(),
                        new ProductWarehouseMappingService.VersionedReason(mapping.version(), "Retire unused location"));
                var closed = warehouses.close(f.admin(), f.warehouse(), closing.version(), "Close after disabling mappings");
                assertThat(closed.lifecycleStatus()).isEqualTo("CLOSED");
                assertThat(mappings.get(f.admin(), mapping.id()).lifecycleStatus()).isEqualTo("DISABLED");
                assertThatThrownBy(() -> mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                        f.product(), f.warehouse(), "Attempt to bypass closure")))
                        .isInstanceOf(ResponseStatusException.class)
                        .hasMessageContaining("closed warehouse");
            } finally { status.setRollbackOnly(); }
        });
    }

    private Fixture fixture() {
        UUID employee = UUID.randomUUID(), session = UUID.randomUUID(), category = UUID.randomUUID();
        UUID product = UUID.randomUUID(), warehouse = UUID.randomUUID();
        String suffix = employee.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",
                bytes(employee), "WMC-" + suffix, employee + "@mapping-closure.test", "Mapping closure test");
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",
                bytes(UUID.randomUUID()), bytes(employee));
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR,CURRENT_TIMESTAMP(6))",
                bytes(session), bytes(employee));
        jdbc.update("INSERT INTO categories(id,category_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",
                bytes(category), "WMC-" + suffix, "Mapping closure category " + suffix);
        jdbc.update("INSERT INTO products(id,sku,product_name,category_id,base_unit_code,lifecycle_status) VALUES(?,?,?,?,'KG','ACTIVE')",
                bytes(product), "WMC-" + suffix, "Mapping closure product " + suffix, bytes(category));
        jdbc.update("INSERT INTO warehouses(id,warehouse_code,name,warehouse_type,address_line_1,city,state,postal_code,lifecycle_status,ever_activated) VALUES(?,?,?,'BULK_STORAGE','1 Closure Road','Pune','Maharashtra','411001','ACTIVE',TRUE)",
                bytes(warehouse), "WMC-" + suffix, "Mapping closure warehouse " + suffix);
        UUID secondWarehouse = UUID.randomUUID();
        jdbc.update("INSERT INTO warehouses(id,warehouse_code,name,warehouse_type,address_line_1,city,state,postal_code,lifecycle_status,ever_activated) VALUES(?,?,?,'BULK_STORAGE','2 Closure Road','Pune','Maharashtra','411001','ACTIVE',TRUE)",
                bytes(secondWarehouse), "WMX-" + suffix, "Other activated warehouse " + suffix);
        Jwt admin = Jwt.withTokenValue("mapping-closure-test").header("alg", "RS256").subject(employee.toString())
                .claim("sid", session.toString()).claim("authorization_version", 0L).build();
        return new Fixture(product, warehouse, admin);
    }

    private static byte[] bytes(UUID value) {
        return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
    }

    private record Fixture(UUID product, UUID warehouse, Jwt admin) { }
}
