package com.stockflow.inventory;

import com.stockflow.platform.database.TestDatabaseGuard;
import com.stockflow.catalogue.ProductCatalogueService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class ProductWarehouseMappingIT {
    @Autowired ProductWarehouseMappingService mappings;
    @Autowired ProductCatalogueService products;
    @Autowired InventoryPostingService postings;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired MockMvc mockMvc;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean InventoryPostingAvailability postingAvailability;

    @Test
    void mappingHttpApiRequiresBearerAndCreatesRestrictedMappingWithoutCsrfForBearer() throws Exception {
        mockMvc.perform(get("/api/product-warehouse-mappings")).andExpect(status().isUnauthorized());
        inRollback(f -> {
            when(jwtDecoder.decode("mapping-api-test")).thenReturn(f.admin());
            try {
                mockMvc.perform(post("/api/product-warehouse-mappings")
                                .header("Authorization", "Bearer mapping-api-test")
                                .contentType("application/json")
                                .content("{\"productId\":\"" + f.product() + "\",\"warehouseId\":\"" + f.warehouse()
                                        + "\",\"reason\":\"HTTP mapping request\"}"))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.lifecycleStatus").value("RESTRICTED"));
            } catch (Exception failure) { throw new AssertionError(failure); }
        });
    }

    @Test
    void provisionerReadRoutesCanLockAuthorizationOutsideAnyCallerTransaction() throws Exception {
        Fixture f = new TransactionTemplate(transactions).execute(status -> fixture());
        Jwt manager = new TransactionTemplate(transactions).execute(status -> warehouseActor(f, "INVENTORY_MANAGER", false));
        String managerToken = "inventory-query-http-test";
        String adminToken = "provisioner-read-http-admin-test";
        when(jwtDecoder.decode(managerToken)).thenReturn(manager);
        when(jwtDecoder.decode(adminToken)).thenReturn(f.admin());
        UUID mappingId = null;
        try {
            var created = mappings.create(manager, new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Inventory query HTTP fixture"));
            mappingId = created.id();
            mappings.enable(manager, mappingId, new ProductWarehouseMappingService.VersionedReason(
                    created.version(), "Enable inventory query HTTP fixture"));

            String warehouse = f.warehouse().toString();
            List<String> failedRoutes = new ArrayList<>();
            assertGetOk(failedRoutes, "/api/product-warehouse-mappings?warehouseId=" + warehouse + "&productId=" + f.product() + "&page=0&size=100", managerToken);
            assertGetOk(failedRoutes, "/api/inventory/balances?warehouseId=" + warehouse + "&page=0&size=100", managerToken);
            assertGetOk(failedRoutes, "/api/inventory/movements?warehouseId=" + warehouse + "&page=0&size=100", managerToken);
            assertGetOk(failedRoutes, "/api/inventory/opening-stock?warehouseId=" + warehouse + "&page=0&size=100", managerToken);
            assertGetOk(failedRoutes, "/api/customers?search=DEMO&page=0&size=100", adminToken);
            assertGetOk(failedRoutes, "/api/purchase-orders?warehouseId=" + warehouse + "&page=0&size=100", adminToken);
            assertGetOk(failedRoutes, "/api/goods-receipts?warehouseId=" + warehouse + "&page=0&size=100", adminToken);
            assertGetOk(failedRoutes, "/api/sales-orders?warehouseId=" + warehouse + "&page=0&size=100", adminToken);
            assertGetOk(failedRoutes, "/api/warehouse-transfers?warehouseId=" + warehouse + "&page=0&size=100", adminToken);
            assertGetOk(failedRoutes, "/api/inventory/adjustments?warehouseId=" + warehouse + "&page=0&size=100", adminToken);
            assertGetOk(failedRoutes, "/api/settings/organization", adminToken);
            assertThat(failedRoutes).isEmpty();
        } finally {
            UUID finalMappingId = mappingId;
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                byte[] adminId = bytes(UUID.fromString(f.admin().getSubject()));
                byte[] managerId = bytes(UUID.fromString(manager.getSubject()));
                if (finalMappingId != null) {
                    jdbc.update("DELETE FROM business_audit_events WHERE resource_id=?", bytes(finalMappingId));
                    jdbc.update("DELETE FROM inventory_balances WHERE mapping_id=?", bytes(finalMappingId));
                    jdbc.update("DELETE FROM product_warehouse_mappings WHERE id=?", bytes(finalMappingId));
                }
                jdbc.update("DELETE FROM business_audit_events WHERE actor_employee_id IN (?,?)", adminId, managerId);
                jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id IN (?,?)", adminId, managerId);
                jdbc.update("DELETE FROM employee_warehouse_assignments WHERE employee_id IN (?,?)", adminId, managerId);
                jdbc.update("DELETE FROM authentication_sessions WHERE employee_id IN (?,?)", adminId, managerId);
                byte[] categoryId = jdbc.queryForObject("SELECT category_id FROM products WHERE id=?", byte[].class, bytes(f.product()));
                jdbc.update("DELETE FROM products WHERE id=?", bytes(f.product()));
                jdbc.update("DELETE FROM categories WHERE id=?", categoryId);
                jdbc.update("DELETE FROM warehouses WHERE id=?", bytes(f.warehouse()));
                jdbc.update("DELETE FROM employees WHERE id IN (?,?)", adminId, managerId);
            });
        }
    }

    private void assertGetOk(List<String> failures, String path, String bearerToken) {
        try {
            int statusCode = mockMvc.perform(get(path).header("Authorization", "Bearer " + bearerToken))
                    .andReturn().getResponse().getStatus();
            if (statusCode != 200) failures.add(path + " returned HTTP " + statusCode);
        } catch (Exception failure) {
            failures.add(path + " raised " + failure.getClass().getSimpleName());
        }
    }

    @Test
    void creationStartsRestrictedAndFirstEnablementCreatesOneZeroBalanceThatReactivationPreserves() {
        inRollback(f -> {
            var created = mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Initial warehouse assortment"));
            assertThat(created.lifecycleStatus()).isEqualTo("RESTRICTED");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM inventory_balances WHERE mapping_id=?", Integer.class,
                    bytes(created.id()))).isZero();

            var enabled = mappings.enable(f.admin(), created.id(),
                    new ProductWarehouseMappingService.VersionedReason(created.version(), "Product and warehouse are ready"));
            UUID balanceId = uuid(jdbc.queryForObject("SELECT id FROM inventory_balances WHERE mapping_id=?", byte[].class,
                    bytes(created.id())));
            assertThat(enabled.lifecycleStatus()).isEqualTo("ENABLED");
            assertThat(jdbc.queryForObject("SELECT physical_quantity FROM inventory_balances WHERE id=?", BigDecimal.class,
                    bytes(balanceId))).isEqualByComparingTo("0");

            jdbc.update("UPDATE inventory_balances SET sellable_quantity=12.375000 WHERE id=?", bytes(balanceId));
            var restricted = mappings.restrict(f.admin(), created.id(),
                    new ProductWarehouseMappingService.VersionedReason(enabled.version(), "Pause ordinary commitments"));
            var reenabled = mappings.enable(f.admin(), created.id(),
                    new ProductWarehouseMappingService.VersionedReason(restricted.version(), "Eligibility restored"));
            assertThat(reenabled.lifecycleStatus()).isEqualTo("ENABLED");
            assertThat(uuid(jdbc.queryForObject("SELECT id FROM inventory_balances WHERE mapping_id=?", byte[].class,
                    bytes(created.id())))).isEqualTo(balanceId);
            assertThat(jdbc.queryForObject("SELECT physical_quantity FROM inventory_balances WHERE id=?", BigDecimal.class,
                    bytes(balanceId))).isEqualByComparingTo("12.375");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM inventory_balances WHERE mapping_id=?", Integer.class,
                    bytes(created.id()))).isEqualTo(1);
        });
    }

    @Test
    void testFixturePostingUpdatesBucketsLedgerSequenceAndBusinessAuditAtomicallyAndIdempotently() {
        when(postingAvailability.enabled(any())).thenReturn(true);
        inRollback(f -> {
            var created = mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Posting fixture mapping"));
            var enabled = mappings.enable(f.admin(), created.id(),
                    new ProductWarehouseMappingService.VersionedReason(created.version(), "Enable posting fixture"));
            UUID source = sourceDocument("GOODS_RECEIPT", f);
            UUID key = UUID.randomUUID(), correlation = UUID.randomUUID();
            var command = new InventoryPostingService.PostingCommand(enabled.id(), f.warehouse(), key, source,
                    InventoryPostingService.MovementType.RECEIPT, 0L, new BigDecimal("10.125"),
                    new BigDecimal("2"), new BigDecimal("1.5"), null, correlation, null, "Controlled test fixture posting");

            var posted = postings.post(f.admin(), command);
            assertThat(posted.sequenceNumber()).isEqualTo(1);
            assertThat(posted.physicalAfter()).isEqualByComparingTo("13.625000");
            assertThat(posted.valuationStatus()).isEqualTo("UNVALUED");
            assertThat(posted.carryingValueDelta()).isNull();
            assertThat(jdbc.queryForObject("SELECT sellable_quantity FROM inventory_balances WHERE mapping_id=?", BigDecimal.class,
                    bytes(enabled.id()))).isEqualByComparingTo("10.125");
            assertThat(jdbc.queryForObject("SELECT damaged_quantity FROM inventory_balances WHERE mapping_id=?", BigDecimal.class,
                    bytes(enabled.id()))).isEqualByComparingTo("2");
            assertThat(jdbc.queryForObject("SELECT quarantined_quantity FROM inventory_balances WHERE mapping_id=?", BigDecimal.class,
                    bytes(enabled.id()))).isEqualByComparingTo("1.5");

            var replay = postings.post(f.admin(), command);
            assertThat(replay.id()).isEqualTo(posted.id());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_movements WHERE mapping_id=?", Integer.class,
                    bytes(enabled.id()))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='STOCK_MOVEMENT' AND resource_id=?",
                    Integer.class, bytes(posted.id()))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT correlation_id FROM business_audit_events WHERE resource_type='STOCK_MOVEMENT' AND resource_id=?",
                    String.class, bytes(posted.id()))).isEqualTo(correlation.toString());
            assertThat(jdbc.queryForObject("SELECT next_posting_sequence FROM inventory_balances WHERE mapping_id=?", Long.class,
                    bytes(enabled.id()))).isEqualTo(2L);

            var collision = new InventoryPostingService.PostingCommand(enabled.id(), f.warehouse(), key, source,
                    InventoryPostingService.MovementType.RECEIPT, 0L, new BigDecimal("11"),
                    new BigDecimal("2"), new BigDecimal("1.5"), null, correlation, null, "Changed duplicate");
            assertThatThrownBy(() -> postings.post(f.admin(), collision))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("Idempotency key");
            var overdraw = posting(enabled.id(), f.warehouse(), UUID.randomUUID(), source,
                    InventoryPostingService.MovementType.ISSUE, 1L, new BigDecimal("-10.126"), BigDecimal.ZERO, BigDecimal.ZERO);
            assertThatThrownBy(() -> postings.post(f.admin(), overdraw))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("must originate from a sales dispatch");
            assertThatThrownBy(() -> postings.post(f.admin(), posting(enabled.id(), f.warehouse(), UUID.randomUUID(), source,
                    InventoryPostingService.MovementType.ISSUE, 1L, new BigDecimal("-1.2345"), BigDecimal.ZERO, BigDecimal.ZERO)))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("must originate from a sales dispatch");
        });
    }

    @Test
    void productionPostingRemainsClosedAndWarehouseAuthorizationIsEnforcedBeforeMutation() throws Exception {
        inRollback(f -> {
            var mapping = mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Posting authorization fixture"));
            var enabled = mappings.enable(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.VersionedReason(mapping.version(), "Enable posting authorization fixture"));
            UUID source = sourceDocument("GOODS_RECEIPT", f);
            var command = posting(enabled.id(), f.warehouse(), UUID.randomUUID(), source,
                    InventoryPostingService.MovementType.RECEIPT, 0L, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO);
            when(postingAvailability.enabled(any())).thenReturn(false);
            assertThatThrownBy(() -> postings.post(f.admin(), command))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("This inventory posting workflow is not enabled.");

            when(postingAvailability.enabled(any())).thenReturn(true);
            Jwt scoped = warehouseActor(f, "INVENTORY_MANAGER", false);
            var scopedPost = postings.post(scoped, command);
            assertThat(scopedPost.physicalAfter()).isEqualByComparingTo("1");
            Jwt auditor = warehouseActor(f, "AUDITOR", false);
            assertThatThrownBy(() -> postings.post(auditor, new InventoryPostingService.PostingCommand(enabled.id(), f.warehouse(),
                    UUID.randomUUID(), source, InventoryPostingService.MovementType.RECEIPT, 1L,
                    BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO, null, UUID.randomUUID(), null, "Auditor denial")))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            var crossWarehouse = new InventoryPostingService.PostingCommand(enabled.id(), UUID.randomUUID(),
                    UUID.randomUUID(), source, InventoryPostingService.MovementType.RECEIPT, 0L,
                    BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO, null, UUID.randomUUID(), null, "Scope denial");
            assertThatThrownBy(() -> postings.post(scoped, crossWarehouse))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_movements WHERE mapping_id=?", Integer.class,
                    bytes(enabled.id()))).isEqualTo(1);
            when(jwtDecoder.decode("posting-http-admin")).thenReturn(f.admin());
            try {
                mockMvc.perform(post("/api/inventory/postings").header("Authorization", "Bearer posting-http-admin")
                                .contentType("application/json").content("{}"))
                        .andExpect(status().isNotFound());
            } catch (Exception failure) { throw new AssertionError(failure); }
        });
    }

    @Test
    void missingAndLegitimateZeroValuationRemainDistinct() {
        when(postingAvailability.enabled(any())).thenReturn(true);
        inRollback(f -> {
            var mapping = mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Valuation boundary fixture"));
            mapping = mappings.enable(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.VersionedReason(mapping.version(), "Enable valuation fixture"));
            UUID source = sourceDocument("GOODS_RECEIPT", f);
            var receipt = new InventoryPostingService.PostingCommand(mapping.id(), f.warehouse(), UUID.randomUUID(), source,
                    InventoryPostingService.MovementType.RECEIPT, 0L, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO,
                    BigDecimal.ZERO, UUID.randomUUID(), null, "Legitimate zero-cost fixture");
            var valued = postings.post(f.admin(), receipt);
            assertThat(valued.valuationStatus()).isEqualTo("VALUED");
            assertThat(jdbc.queryForObject("SELECT carrying_value FROM inventory_balances WHERE mapping_id=?", BigDecimal.class,
                    bytes(mapping.id()))).isEqualByComparingTo("0");
            assertThat(jdbc.queryForObject("SELECT carrying_value_delta FROM stock_movements WHERE id=?", BigDecimal.class,
                    bytes(valued.id()))).isEqualByComparingTo("0");

            var missingValuation = posting(mapping.id(), f.warehouse(), UUID.randomUUID(), source,
                    InventoryPostingService.MovementType.RECEIPT, 1L, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO);
            assertThatThrownBy(() -> postings.post(f.admin(), missingValuation))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("requires a valuation delta");
            var zeroValueReceipt = new InventoryPostingService.PostingCommand(mapping.id(), f.warehouse(), UUID.randomUUID(), source,
                    InventoryPostingService.MovementType.RECEIPT, 1L, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO,
                    BigDecimal.ZERO, UUID.randomUUID(), null, "Zero carrying value receipt fixture");
            assertThat(postings.post(f.admin(), zeroValueReceipt).physicalAfter()).isEqualByComparingTo("2");
            assertThat(jdbc.queryForObject("SELECT valuation_status FROM inventory_balances WHERE mapping_id=?", String.class,
                    bytes(mapping.id()))).isEqualTo("VALUED");
        });
    }

    @Test
    void bucketTransferCanBeReversedWithoutChangingPhysicalTotalAndOnlyOnce() {
        when(postingAvailability.enabled(any())).thenReturn(true);
        inRollback(f -> {
            var mapping = mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Reversal fixture"));
            mapping = mappings.enable(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.VersionedReason(mapping.version(), "Enable reversal fixture"));
            UUID source = sourceDocument("GOODS_RECEIPT", f);
            var receipt = postings.post(f.admin(), new InventoryPostingService.PostingCommand(mapping.id(), f.warehouse(),
                    UUID.randomUUID(), source, InventoryPostingService.MovementType.RECEIPT, 0L,
                    new BigDecimal("2"), BigDecimal.ZERO, BigDecimal.ZERO, null, UUID.randomUUID(), null, "Reversal stock fixture"));
            var transfer = postings.post(f.admin(), new InventoryPostingService.PostingCommand(mapping.id(), f.warehouse(),
                    UUID.randomUUID(), source, InventoryPostingService.MovementType.BUCKET_TRANSFER, 1L,
                    BigDecimal.ONE.negate(), BigDecimal.ONE, BigDecimal.ZERO, null, UUID.randomUUID(), null, "Bucket transfer fixture"));
            assertThat(transfer.physicalAfter()).isEqualByComparingTo("2");

            UUID reversalKey = UUID.randomUUID();
            var reversal = new InventoryPostingService.PostingCommand(mapping.id(), f.warehouse(), reversalKey, source,
                    InventoryPostingService.MovementType.REVERSAL, 2L, BigDecimal.ONE, BigDecimal.ONE.negate(),
                    BigDecimal.ZERO, null, UUID.randomUUID(), transfer.id(), "Reverse bucket transfer fixture");
            var reversed = postings.post(f.admin(), reversal);
            assertThat(reversed.sequenceNumber()).isEqualTo(3);
            assertThat(reversed.physicalAfter()).isEqualByComparingTo("2");
            assertThat(jdbc.queryForObject("SELECT reversal_of_movement_id FROM stock_movements WHERE id=?", byte[].class,
                    bytes(reversed.id()))).containsExactly(bytes(transfer.id()));

            var replay = postings.post(f.admin(), reversal);
            assertThat(replay.id()).isEqualTo(reversed.id());
            var secondReversal = new InventoryPostingService.PostingCommand(mapping.id(), f.warehouse(), UUID.randomUUID(), source,
                    InventoryPostingService.MovementType.REVERSAL, 3L, BigDecimal.ONE, BigDecimal.ONE.negate(),
                    BigDecimal.ZERO, null, UUID.randomUUID(), transfer.id(), "Second reversal is denied");
            assertThatThrownBy(() -> postings.post(f.admin(), secondReversal))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("already been reversed");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_movements WHERE mapping_id=?", Integer.class,
                    bytes(mapping.id()))).isEqualTo(3);
        });
    }

    @Test
    void disablingRequiresZeroStockAndDisabledCorrectionReopensOnlyAsRestricted() {
        inRollback(f -> {
            var mapping = mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Initial warehouse assortment"));
            var enabled = mappings.enable(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.VersionedReason(mapping.version(), "Enable mapping"));
            jdbc.update("UPDATE inventory_balances SET sellable_quantity=1 WHERE mapping_id=?", bytes(mapping.id()));
            assertThatThrownBy(() -> mappings.disable(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.VersionedReason(enabled.version(), "Disable mapping")))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("zero physical stock");

            jdbc.update("UPDATE inventory_balances SET sellable_quantity=0 WHERE mapping_id=?", bytes(mapping.id()));
            var restricted = mappings.restrict(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.VersionedReason(enabled.version(), "Restrict before retirement"));
            var disabled = mappings.disable(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.VersionedReason(restricted.version(), "Retire this mapping"));
            assertThatThrownBy(() -> mappings.enable(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.VersionedReason(disabled.version(), "Direct reactivation")))
                    .isInstanceOf(ResponseStatusException.class);

            var reopened = mappings.reopenForCorrection(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.VersionedReason(disabled.version(), "Correct the product location record"));
            assertThat(reopened.lifecycleStatus()).isEqualTo("RESTRICTED");
            var procurement = mappings.evaluate(f.admin(), mapping.id(), "PROCUREMENT");
            assertThat(procurement.eligible()).isFalse();
            assertThat(procurement.executionAvailable()).isFalse();
            assertThat(procurement.blockers()).extracting(ProductWarehouseMappingService.Blocker::code)
                    .contains("MAPPING_NOT_ENABLED", "OPERATION_WORKFLOW_NOT_IMPLEMENTED");
            var clearance = mappings.evaluate(f.admin(), mapping.id(), "OUTGOING_CLEARANCE");
            assertThat(clearance.operationClass()).isEqualTo("OUTGOING_CLEARANCE");
            assertThat(clearance.eligible()).isFalse();
            assertThat(clearance.blockers()).extracting(ProductWarehouseMappingService.Blocker::code)
                    .contains("CONTROLLED_WORKFLOW_NOT_IMPLEMENTED");
            assertThat(clearance.deferredDependencies()).contains("TRANSFERS", "ADJUSTMENTS", "RETURNS");
            jdbc.update("UPDATE warehouses SET lifecycle_status='SUSPENDED',suspension_category='ADMINISTRATIVE',safety_restriction=NULL,allow_outgoing_transfers=FALSE WHERE id=?",
                    bytes(f.warehouse()));
            var controlled = mappings.evaluate(f.admin(), mapping.id(), "OUTGOING_CLEARANCE");
            assertThat(controlled.configurationEligible()).isTrue();
            assertThat(controlled.blockers()).extracting(ProductWarehouseMappingService.Blocker::code)
                    .containsExactly("CONTROLLED_WORKFLOW_NOT_IMPLEMENTED");
            assertThat(controlled.eligible()).isFalse();
            assertThat(controlled.executionAvailable()).isFalse();
        });
    }

    @Test
    void mappingDisableChecksDamagedAndQuarantinedPhysicalBucketsToo() {
        inRollback(f -> {
            var mapping = mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Non-sellable bucket dependency fixture"));
            var enabled = mappings.enable(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.VersionedReason(mapping.version(), "Enable mapping"));
            jdbc.update("UPDATE inventory_balances SET damaged_quantity=0.125 WHERE mapping_id=?", bytes(mapping.id()));
            assertThatThrownBy(() -> mappings.disable(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.VersionedReason(enabled.version(), "Damaged stock blocks disablement")))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("zero physical stock");
            jdbc.update("UPDATE inventory_balances SET damaged_quantity=0,quarantined_quantity=0.25 WHERE mapping_id=?", bytes(mapping.id()));
            assertThatThrownBy(() -> mappings.disable(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.VersionedReason(enabled.version(), "Quarantined stock blocks disablement")))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("zero physical stock");
        });
    }

    @Test
    void thresholdsAcceptConfiguredZeroEnforceOrderingAndRespectBaseUnitPrecision() {
        inRollback(f -> {
            var mapping = mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Initial warehouse assortment"));
            var configured = mappings.updateThresholds(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.ThresholdCommand("0", "12.375", mapping.version(), "Set reorder levels"));
            assertThat(configured.lowStockThreshold()).isEqualTo("0.000000");
            assertThat(configured.reorderThreshold()).isEqualTo("12.375000");

            assertThatThrownBy(() -> mappings.updateThresholds(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.ThresholdCommand("12.376", "12.375", configured.version(), "Invalid order")))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> mappings.updateThresholds(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.ThresholdCommand("1.2345", "2", configured.version(), "Too precise")))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> mappings.updateThresholds(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.ThresholdCommand("-0.001", null, configured.version(), "Negative")))
                    .isInstanceOf(IllegalArgumentException.class);
            jdbc.update("UPDATE products SET base_unit_code='PCS' WHERE id=?", bytes(f.product()));
            assertThatThrownBy(() -> mappings.updateThresholds(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.ThresholdCommand("1.1", null, configured.version(), "Fractional whole-unit threshold")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("whole quantities");
        });
    }

    @Test
    void duplicateProductWarehousePairIsRejectedAndListIsScopedBeforeCounting() {
        inRollback(f -> {
            var first = mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Initial warehouse assortment"));
            assertThatThrownBy(() -> mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Duplicate mapping")))
                    .isInstanceOf(ResponseStatusException.class);
            assertThat(mappings.search(f.admin(), f.warehouse(), null, null, null, 0, 25).totalElements()).isEqualTo(1);
            assertThat(mappings.get(f.admin(), first.id()).productId()).isEqualTo(f.product());
        });
    }

    @Test
    void inactiveProductAndSuspendedOrClosingWarehouseBlockOrdinaryEnablement() {
        inRollback(f -> {
            var mapping = mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Initial warehouse assortment"));
            jdbc.update("UPDATE products SET lifecycle_status='INACTIVE' WHERE id=?", bytes(f.product()));
            assertThat(mappings.evaluate(f.admin(), mapping.id(), "PROCUREMENT").blockers())
                    .extracting(ProductWarehouseMappingService.Blocker::code)
                    .contains("PRODUCT_NOT_ACTIVE", "MAPPING_NOT_ENABLED");
            assertThatThrownBy(() -> mappings.enable(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.VersionedReason(mapping.version(), "Should be blocked")))
                    .isInstanceOf(ResponseStatusException.class);

            jdbc.update("UPDATE products SET lifecycle_status='ACTIVE' WHERE id=?", bytes(f.product()));
            jdbc.update("UPDATE warehouses SET allow_new_procurement=FALSE WHERE id=?", bytes(f.warehouse()));
            assertThat(mappings.evaluate(f.admin(), mapping.id(), "PROCUREMENT").blockers())
                    .extracting(ProductWarehouseMappingService.Blocker::code)
                    .contains("PROCUREMENT_CONTROL_DISABLED");
            jdbc.update("UPDATE warehouses SET allow_new_procurement=TRUE WHERE id=?", bytes(f.warehouse()));
            jdbc.update("UPDATE warehouses SET lifecycle_status='SUSPENDED',suspension_category='SAFETY',safety_restriction='SAFETY' WHERE id=?",
                    bytes(f.warehouse()));
            assertThat(mappings.evaluate(f.admin(), mapping.id(), "PHYSICAL_RECEIPT").blockers())
                    .extracting(ProductWarehouseMappingService.Blocker::code)
                    .contains("SAFETY_RESTRICTION", "CONTROLLED_WORKFLOW_NOT_IMPLEMENTED");
            jdbc.update("UPDATE warehouses SET lifecycle_status='ACTIVE',suspension_category=NULL,safety_restriction='SAFETY' WHERE id=?",
                    bytes(f.warehouse()));
            assertThat(mappings.evaluate(f.admin(), mapping.id(), "INCOMING_TRANSFER").blockers())
                    .extracting(ProductWarehouseMappingService.Blocker::code)
                    .doesNotContain("SAFETY_RESTRICTION");
            jdbc.update("UPDATE warehouses SET lifecycle_status='CLOSING',suspension_category=NULL,safety_restriction=NULL WHERE id=?",
                    bytes(f.warehouse()));
            assertThat(mappings.evaluate(f.admin(), mapping.id(), "PROCUREMENT").blockers())
                    .extracting(ProductWarehouseMappingService.Blocker::code)
                    .contains("WAREHOUSE_CLOSING");
        });
    }

    @Test
    void productArchivalRestrictsEligibleMappingsAtomicallyAndRejectsPhysicalStock() {
        inRollback(f -> {
            var mapping = mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Initial warehouse assortment"));
            mappings.enable(f.admin(), mapping.id(),
                    new ProductWarehouseMappingService.VersionedReason(mapping.version(), "Enable mapping"));
            jdbc.update("UPDATE products SET lifecycle_status='INACTIVE' WHERE id=?", bytes(f.product()));
            jdbc.update("UPDATE inventory_balances SET sellable_quantity=1 WHERE mapping_id=?", bytes(mapping.id()));
            assertThatThrownBy(() -> products.archive(f.admin(), f.product(), new ProductCatalogueService.LifecycleCommand(0L, "Retire unused product")))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("operational dependencies");
            jdbc.update("UPDATE inventory_balances SET sellable_quantity=0 WHERE mapping_id=?", bytes(mapping.id()));
            var archived = products.archive(f.admin(), f.product(), new ProductCatalogueService.LifecycleCommand(0L, "Retire unused product"));
            assertThat(archived.status().name()).isEqualTo("ARCHIVED");
            assertThat(mappings.get(f.admin(), mapping.id()).lifecycleStatus()).isEqualTo("RESTRICTED");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='PRODUCT_WAREHOUSE_MAPPING' AND resource_id=? AND action='PRODUCT_ARCHIVAL_RESTRICTED_MAPPING'", Integer.class,
                    bytes(mapping.id()))).isEqualTo(1);
        });
    }

    @Test
    void scopedInventoryManagerCanManageButGlobalCatalogueGrantAloneCannot() {
        inRollback(f -> {
            var mapping = mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "Initial warehouse assortment"));
            Jwt scoped = warehouseActor(f, "INVENTORY_MANAGER", false);
            UUID secondWarehouse = UUID.randomUUID();
            String suffix = secondWarehouse.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
            jdbc.update("INSERT INTO warehouses(id,warehouse_code,name,warehouse_type,address_line_1,city,state,postal_code,lifecycle_status,ever_activated) VALUES(?,?,?,'BULK_STORAGE','2 Mapping Road','Pune','Maharashtra','411001','ACTIVE',TRUE)",
                    bytes(secondWarehouse), "MAP-" + suffix, "Other mapping warehouse " + suffix);
            mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(f.product(), secondWarehouse, "Other authorized warehouse"));
            assertThat(mappings.search(scoped, null, null, null, "Mapping product", 0, 25).totalElements()).isEqualTo(1);
            var updated = mappings.updateThresholds(scoped, mapping.id(),
                    new ProductWarehouseMappingService.ThresholdCommand("0", null, mapping.version(), "Scoped manager update"));
            assertThat(updated.lowStockThreshold()).isEqualTo("0.000000");

            Jwt globalOnly = warehouseActor(f, "INVENTORY_MANAGER", true);
            assertThatThrownBy(() -> mappings.updateThresholds(globalOnly, mapping.id(),
                    new ProductWarehouseMappingService.ThresholdCommand("1", null, updated.version(), "Global grant is insufficient")))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> mappings.get(globalOnly, mapping.id()))
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode().value()).isEqualTo(404));

            Jwt auditor = warehouseActor(f, "AUDITOR", false);
            assertThat(mappings.get(auditor, mapping.id()).id()).isEqualTo(mapping.id());
            assertThatThrownBy(() -> mappings.updateThresholds(auditor, mapping.id(),
                    new ProductWarehouseMappingService.ThresholdCommand("1", null, updated.version(), "Auditor is read only")))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        });
    }

    @Test
    void mappingHttpApiEnforcesWarehouseScopeRoleAndDefaultDenyForOperationalExecution() throws Exception {
        mockMvc.perform(get("/api/product-warehouse-mappings")).andExpect(status().isUnauthorized());
        inRollback(f -> {
            var mapping = mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), f.warehouse(), "HTTP scope fixture"));
            when(jwtDecoder.decode("mapping-http-admin")).thenReturn(f.admin());
            Jwt manager = warehouseActor(f, "INVENTORY_MANAGER", false);
            Jwt procurement = warehouseActor(f, "PROCUREMENT_MANAGER", false);
            Jwt warehouseStaff = warehouseActor(f, "WAREHOUSE_STAFF", false);
            Jwt sales = warehouseActor(f, "SALES_MANAGER", false);
            Jwt auditor = warehouseActor(f, "AUDITOR", false);
            Jwt globalOnly = warehouseActor(f, "INVENTORY_MANAGER", true);
            UUID otherWarehouse = UUID.randomUUID();
            String suffix = otherWarehouse.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
            jdbc.update("INSERT INTO warehouses(id,warehouse_code,name,warehouse_type,address_line_1,city,state,postal_code,lifecycle_status,ever_activated) VALUES(?,?,?,'BULK_STORAGE','2 Mapping Road','Pune','Maharashtra','411001','ACTIVE',TRUE)",
                    bytes(otherWarehouse), "MAP-" + suffix, "HTTP other warehouse " + suffix);
            var otherMapping = mappings.create(f.admin(), new ProductWarehouseMappingService.CreateMapping(
                    f.product(), otherWarehouse, "Cross-scope HTTP fixture"));

            when(jwtDecoder.decode("mapping-http-manager")).thenReturn(manager);
            when(jwtDecoder.decode("mapping-http-procurement")).thenReturn(procurement);
            when(jwtDecoder.decode("mapping-http-staff")).thenReturn(warehouseStaff);
            when(jwtDecoder.decode("mapping-http-sales")).thenReturn(sales);
            when(jwtDecoder.decode("mapping-http-auditor")).thenReturn(auditor);
            when(jwtDecoder.decode("mapping-http-global-only")).thenReturn(globalOnly);

            try {
                mockMvc.perform(get("/api/product-warehouse-mappings/{id}", mapping.id())
                                .header("Authorization", "Bearer mapping-http-admin"))
                        .andExpect(status().isOk());
                mockMvc.perform(get("/api/product-warehouse-mappings/{id}", mapping.id())
                                .header("Authorization", "Bearer mapping-http-manager"))
                        .andExpect(status().isOk());
                mockMvc.perform(get("/api/product-warehouse-mappings/{id}", mapping.id())
                                .header("Authorization", "Bearer mapping-http-procurement"))
                        .andExpect(status().isOk());
                mockMvc.perform(get("/api/product-warehouse-mappings/{id}", mapping.id())
                                .header("Authorization", "Bearer mapping-http-staff"))
                        .andExpect(status().isOk());
                mockMvc.perform(get("/api/product-warehouse-mappings/{id}", mapping.id())
                                .header("Authorization", "Bearer mapping-http-sales"))
                        .andExpect(status().isOk());
                mockMvc.perform(get("/api/product-warehouse-mappings/{id}", otherMapping.id())
                                .header("Authorization", "Bearer mapping-http-manager"))
                        .andExpect(status().isNotFound());
                mockMvc.perform(put("/api/product-warehouse-mappings/{id}/thresholds", mapping.id())
                                .header("Authorization", "Bearer mapping-http-procurement")
                                .contentType("application/json")
                                .content("{\"lowStockThreshold\":\"1\",\"expectedVersion\":1,\"reason\":\"Role cannot update thresholds\"}"))
                        .andExpect(status().isForbidden());
                mockMvc.perform(put("/api/product-warehouse-mappings/{id}/thresholds", mapping.id())
                                .header("Authorization", "Bearer mapping-http-staff")
                                .contentType("application/json")
                                .content("{\"lowStockThreshold\":\"1\",\"expectedVersion\":1,\"reason\":\"Role cannot update thresholds\"}"))
                        .andExpect(status().isForbidden());
                mockMvc.perform(put("/api/product-warehouse-mappings/{id}/thresholds", mapping.id())
                                .header("Authorization", "Bearer mapping-http-sales")
                                .contentType("application/json")
                                .content("{\"lowStockThreshold\":\"1\",\"expectedVersion\":1,\"reason\":\"Role cannot update thresholds\"}"))
                        .andExpect(status().isForbidden());
                mockMvc.perform(put("/api/product-warehouse-mappings/{id}/thresholds", mapping.id())
                                .header("Authorization", "Bearer mapping-http-manager")
                                .contentType("application/json")
                                .content("{\"lowStockThreshold\":\"0\",\"reorderThreshold\":\"5\",\"expectedVersion\":0,\"reason\":\"HTTP scoped threshold\"}"))
                        .andExpect(status().isOk());
                mockMvc.perform(get("/api/product-warehouse-mappings/{id}/eligibility?operation=PROCUREMENT", mapping.id())
                                .header("Authorization", "Bearer mapping-http-manager"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.executionAvailable").value(false));
                mockMvc.perform(get("/api/product-warehouse-mappings/{id}", mapping.id())
                                .header("Authorization", "Bearer mapping-http-auditor"))
                        .andExpect(status().isOk());
                mockMvc.perform(put("/api/product-warehouse-mappings/{id}/thresholds", mapping.id())
                                .header("Authorization", "Bearer mapping-http-auditor")
                                .contentType("application/json")
                                .content("{\"lowStockThreshold\":\"1\",\"expectedVersion\":1,\"reason\":\"Auditor write denial\"}"))
                        .andExpect(status().isForbidden());
                mockMvc.perform(get("/api/product-warehouse-mappings/{id}", mapping.id())
                                .header("Authorization", "Bearer mapping-http-global-only"))
                        .andExpect(status().isNotFound());
            } catch (Exception failure) { throw new AssertionError(failure); }
        });
    }

    private UUID sourceDocument(String type, Fixture fixture) {
        UUID source = UUID.randomUUID();
        UUID documentId = UUID.randomUUID();
        if (type.equals("GOODS_RECEIPT")) {
            UUID supplier=UUID.randomUUID(),order=UUID.randomUUID();
            jdbc.update("INSERT INTO suppliers(id,supplier_code,legal_name,supplier_type,gst_registration_status,lifecycle_status) VALUES(?,?,'Mapping fixture supplier','DISTRIBUTOR','UNREGISTERED','ACTIVE')",
                    bytes(supplier),"SUP-"+Long.toUnsignedString(UUID.randomUUID().getMostSignificantBits()));
            jdbc.update("INSERT INTO purchase_orders(id,order_number,idempotency_key,supplier_id,warehouse_id,status,expected_delivery_date,net_total,tax_total,order_total,created_by,reason,created_at) VALUES(?,?,?,?,?,'DRAFT',CURRENT_DATE,0,0,0,?,'Mapping fixture',CURRENT_TIMESTAMP(6))",
                    bytes(order),"PO-"+UUID.randomUUID().toString().replace("-","").substring(0,12),bytes(UUID.randomUUID()),bytes(supplier),bytes(fixture.warehouse()),bytes(UUID.fromString(fixture.admin().getSubject())));
            jdbc.update("INSERT INTO goods_receipts(id,receipt_number,purchase_order_id,warehouse_id,idempotency_key,request_fingerprint,status,received_by,reason,correlation_id,received_at) VALUES(?,?,?,?,?,?,'POSTED',?,'Mapping fixture',?,CURRENT_TIMESTAMP(6))",
                    bytes(documentId),"GRN-"+UUID.randomUUID().toString().replace("-","").substring(0,12),bytes(order),bytes(fixture.warehouse()),bytes(UUID.randomUUID()),"0".repeat(64),bytes(UUID.fromString(fixture.admin().getSubject())),bytes(UUID.randomUUID()));
        }
        jdbc.update("INSERT INTO inventory_source_documents(id,document_type,document_id) VALUES(?,?,?)",
                bytes(source), type, bytes(documentId));
        return source;
    }

    private static InventoryPostingService.PostingCommand posting(UUID mappingId, UUID warehouseId, UUID key, UUID source,
            InventoryPostingService.MovementType type, long version, BigDecimal sellable, BigDecimal damaged, BigDecimal quarantined) {
        return new InventoryPostingService.PostingCommand(mappingId, warehouseId, key, source, type, version,
                sellable, damaged, quarantined, null, UUID.randomUUID(), null, "Posting test command");
    }

    private void inRollback(Consumer<Fixture> work) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            try { work.accept(fixture()); }
            finally { status.setRollbackOnly(); }
        });
    }

    private Fixture fixture() {
        UUID employee = UUID.randomUUID(), session = UUID.randomUUID(), category = UUID.randomUUID();
        UUID product = UUID.randomUUID(), warehouse = UUID.randomUUID();
        String suffix = employee.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",
                bytes(employee), "MAP-" + suffix, employee + "@mapping.test", "Mapping test");
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",
                bytes(UUID.randomUUID()), bytes(employee));
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR,CURRENT_TIMESTAMP(6))",
                bytes(session), bytes(employee));
        jdbc.update("INSERT INTO categories(id,category_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",
                bytes(category), "MAP-" + suffix, "Mapping category " + suffix);
        jdbc.update("INSERT INTO products(id,sku,product_name,category_id,base_unit_code,lifecycle_status) VALUES(?,?,?,?,'KG','ACTIVE')",
                bytes(product), "MAP-" + suffix, "Mapping product " + suffix, bytes(category));
        jdbc.update("INSERT INTO warehouses(id,warehouse_code,name,warehouse_type,address_line_1,city,state,postal_code,lifecycle_status,ever_activated) VALUES(?,?,?,'BULK_STORAGE','1 Mapping Road','Pune','Maharashtra','411001','ACTIVE',TRUE)",
                bytes(warehouse), "MAP-" + suffix, "Mapping warehouse " + suffix);
        Jwt admin = Jwt.withTokenValue("mapping-test").header("alg", "RS256").subject(employee.toString())
                .claim("sid", session.toString()).claim("authorization_version", 0L).build();
        return new Fixture(admin, product, warehouse);
    }

    private Jwt warehouseActor(Fixture f, String role, boolean globalGrantOnly) {
        UUID employee = UUID.randomUUID(), session = UUID.randomUUID();
        String suffix = employee.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",
                bytes(employee), "MAP-" + suffix, employee + "@mapping.test", "Scoped mapping manager");
        if (globalGrantOnly) {
            jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,?,?)",
                    bytes(UUID.randomUUID()), bytes(employee), role, bytes(UUID.fromString(f.admin().getSubject())));
        } else {
            UUID assignment = UUID.randomUUID();
            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",
                    bytes(assignment), bytes(employee), bytes(f.warehouse()));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,?,?,?)",
                    bytes(UUID.randomUUID()), bytes(employee), role, bytes(assignment), bytes(f.warehouse()));
        }
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR,CURRENT_TIMESTAMP(6))",
                bytes(session), bytes(employee));
        return Jwt.withTokenValue("mapping-scoped-test").header("alg", "RS256").subject(employee.toString())
                .claim("sid", session.toString()).claim("authorization_version", 0L).build();
    }

    private static byte[] bytes(UUID value) {
        return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
    }

    private static UUID uuid(byte[] value) {
        ByteBuffer buffer = ByteBuffer.wrap(value);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    private record Fixture(Jwt admin, UUID product, UUID warehouse) { }
}
