package com.stockflow.catalogue;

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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class ProductCatalogueIT {
    @Autowired ProductCatalogueService products;
    @Autowired ProductCommercialService commercial;
    @Autowired CategoryCatalogueService categories;
    @Autowired ProductCategoryDependencyStore productCategoryDependencies;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void createsDraftWithAtomicAutomaticSkuAndCanonicalManualSku() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var generated = create(admin, null, "Tomato seed", null, null);
            var manual = create(admin, "  sku_fresh-01 ", "Tomato seed premium", null, null);
            assertThat(generated.sku()).startsWith("SF-").matches("SF-[0-9]{6,}");
            assertThat(manual.sku()).isEqualTo("SKU_FRESH-01");
            assertThat(generated.status()).isEqualTo(ProductStatus.DRAFT);
            var archivedDraft = products.archive(admin, generated.id(), command(generated.version(), "Unused draft"));
            assertThat(archivedDraft.status()).isEqualTo(ProductStatus.ARCHIVED);
            assertThatThrownBy(() -> create(admin, generated.sku(), "Replacement", null, null))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("SKU");
            assertThatThrownBy(() -> create(admin, "sku_fresh-01", "Duplicate", null, null))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("SKU");
            var incompleteDraft = create(admin, null, "Incomplete", null, null);
            assertThatThrownBy(() -> products.activate(admin, incompleteDraft.id(), command(incompleteDraft.version(), "Ready")))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("category");
        });
    }

    @Test
    void allocationSkipsManualCollisionsAndExpandsBeyondSixDigits() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            long sequence = System.currentTimeMillis();
            jdbc.update("UPDATE product_sku_allocation SET next_value=? WHERE allocation_id=1", sequence - 1);
            create(admin, "SF-" + sequence, "Manual sequence collision", null, null);
            assertThat(create(admin, null, "Skip occupied sequence", null, null).sku())
                    .isEqualTo("SF-" + (sequence + 1));
        });
    }

    @Test
    void validatesReferencesAndRequiresCompleteActiveCategoryAncestryBeforeActivation() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            assertThatThrownBy(() -> create(admin, null, "Bad category", UUID.randomUUID(), null))
                    .isInstanceOf(ResponseStatusException.class);
            assertThatThrownBy(() -> create(admin, null, "Bad unit", null, "ZZZ"))
                    .isInstanceOf(ResponseStatusException.class);

            var root = categories.create(admin,
                    new CategoryCatalogueService.CreateCategory("PRODUCT-ROOT", "Product root", null, null));
            var child = categories.create(admin,
                    new CategoryCatalogueService.CreateCategory("PRODUCT-CHILD", "Product child", null, root.id()));
            var inactiveChild = categories.deactivate(admin, child.id(),
                    new CategoryCatalogueService.LifecycleCommand(child.version(), "Pause child"));
            var inactiveRoot = categories.deactivate(admin, root.id(),
                    new CategoryCatalogueService.LifecycleCommand(root.version(), "Pause root"));
            var product = create(admin, null, "Tomato seed", child.id(), "PCS");
            var inactiveProduct = product;
            assertThatThrownBy(() -> products.activate(admin, inactiveProduct.id(), command(inactiveProduct.version(), "Activate")))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("active category");

            var activeRoot = categories.reactivate(admin, inactiveRoot.id(),
                    new CategoryCatalogueService.LifecycleCommand(inactiveRoot.version(), "Restore root"));
            var activeChild = categories.reactivate(admin, inactiveChild.id(),
                    new CategoryCatalogueService.LifecycleCommand(inactiveChild.version(), "Restore child"));
            product = products.get(admin, product.id());
            var active = products.activate(admin, product.id(), command(product.version(), "Activate"));
            assertThat(active.status()).isEqualTo(ProductStatus.ACTIVE);
            assertThat(active.categoryId()).isEqualTo(child.id());
            assertThat(active.baseUnitCode()).isEqualTo("PCS");
            assertThat(categories.get(admin, activeRoot.id()).status()).isEqualTo(CategoryStatus.ACTIVE);
            assertThat(activeChild.status()).isEqualTo(CategoryStatus.ACTIVE);
        });
    }

    @Test
    void categoryLifecycleIsBlockedByProductDependenciesInAffectedSubtree() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var root = categories.create(admin,
                    new CategoryCatalogueService.CreateCategory("DEPENDENCY-ROOT", "Dependency root", null, null));
            var product = create(admin, null, "Dependent seed", root.id(), "PCS");
            product = products.activate(admin, product.id(), command(product.version(), "Activate"));
            assertThatThrownBy(() -> categories.deactivate(admin, root.id(),
                    new CategoryCatalogueService.LifecycleCommand(root.version(), "Pause category")))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Active products");
            product = products.deactivate(admin, product.id(), command(product.version(), "Pause product"));
            var inactiveRoot = categories.deactivate(admin, root.id(),
                    new CategoryCatalogueService.LifecycleCommand(root.version(), "Pause category"));
            assertThatThrownBy(() -> categories.archive(admin, root.id(),
                    new CategoryCatalogueService.LifecycleCommand(inactiveRoot.version(), "Archive category")))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("products");

            products.archive(admin, product.id(), command(product.version(), "Archive unused item"));
            var archivedCategory = categories.archive(admin, root.id(),
                    new CategoryCatalogueService.LifecycleCommand(inactiveRoot.version(), "Archive category"));
            assertThat(archivedCategory.status()).isEqualTo(CategoryStatus.ARCHIVED);
        });
    }

    @Test
    void descendantProductDependencyBlocksLeafDeactivationAndIsFoundInRootSubtreeQuery() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var root = categories.create(admin,
                    new CategoryCatalogueService.CreateCategory("DESC-ROOT", "Descendant root", null, null));
            var child = categories.create(admin,
                    new CategoryCatalogueService.CreateCategory("DESC-CHILD", "Descendant child", null, root.id()));
            var product = create(admin, null, "Product under descendant", child.id(), "PCS");
            product = products.activate(admin, product.id(), command(product.version(), "Activate product"));

            assertThatThrownBy(() -> categories.deactivate(admin, root.id(),
                    new CategoryCatalogueService.LifecycleCommand(root.version(), "Pause root")))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("active descendants");
            var subtreeProducts = productCategoryDependencies.lockActiveProductsReferencing(List.of(root.id(), child.id()));
            assertThat(subtreeProducts).extracting(CategoryCatalogueStore::uuid).containsExactly(product.id());

            assertThatThrownBy(() -> categories.deactivate(admin, child.id(),
                    new CategoryCatalogueService.LifecycleCommand(child.version(), "Pause child")))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Active products");
            assertThat(categories.get(admin, root.id()).status()).isEqualTo(CategoryStatus.ACTIVE);
            assertThat(categories.get(admin, child.id()).status()).isEqualTo(CategoryStatus.ACTIVE);
            assertThat(products.get(admin, product.id()).status()).isEqualTo(ProductStatus.ACTIVE);
            assertThat(businessAuditActions("CATEGORY", child.id())).containsExactly("CREATED");
        });
    }

    @Test
    void lifecycleRestoresOnlyToInactiveAndRejectsStaleOrArchivedWrites() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var category = categories.create(admin,
                    new CategoryCatalogueService.CreateCategory("LIFECYCLE-ROOT", "Lifecycle", null, null));
            var product = create(admin, null, "Lifecycle product", category.id(), "KG");
            var active = products.activate(admin, product.id(), command(product.version(), "Activate"));
            assertThatThrownBy(() -> products.update(admin, active.id(), update(active, "Stale name", active.version() - 1)))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("changed");
            var inactive = products.deactivate(admin, active.id(), command(active.version(), "Seasonal pause"));
            var activeAgain = products.activate(admin, inactive.id(), command(inactive.version(), "Resume"));
            assertThatThrownBy(() -> products.archive(admin, activeAgain.id(), command(activeAgain.version(), "Invalid archive")))
                    .isInstanceOf(ResponseStatusException.class);
            var inactiveAgain = products.deactivate(admin, activeAgain.id(), command(activeAgain.version(), "Pause"));
            var archived = products.archive(admin, inactiveAgain.id(), command(inactiveAgain.version(), "Retired"));
            assertThatThrownBy(() -> products.update(admin, archived.id(), update(archived, "Forbidden", archived.version())))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Archived");
            var inactiveCategory = categories.deactivate(admin, category.id(),
                    new CategoryCatalogueService.LifecycleCommand(category.version(), "Pause category"));
            var archivedCategory = categories.archive(admin, category.id(),
                    new CategoryCatalogueService.LifecycleCommand(inactiveCategory.version(), "Archive category"));
            assertThatThrownBy(() -> products.restore(admin, archived.id(), command(archived.version(), "Restore")))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Archived categories");
            categories.restore(admin, archivedCategory.id(),
                    new CategoryCatalogueService.LifecycleCommand(archivedCategory.version(), "Restore category"));
            var restored = products.restore(admin, archived.id(), command(archived.version(), "Restore for review"));
            assertThat(restored.status()).isEqualTo(ProductStatus.INACTIVE);
            assertThatThrownBy(() -> products.activate(admin, restored.id(), command(restored.version(), "Activate")))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("active category");
        });
    }

    @Test
    void categoryAndBaseUnitUpdatesAreVersionedAndAudited() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var first = categories.create(admin, new CategoryCatalogueService.CreateCategory("FIRST", "First", null, null));
            var second = categories.create(admin, new CategoryCatalogueService.CreateCategory("SECOND", "Second", null, null));
            var product = create(admin, null, "Original", first.id(), "PCS");
            var changed = products.update(admin, product.id(), new ProductCatalogueService.UpdateProduct(
                    "Changed", second.id(), "KG", "Description", "Brand", "Maker", "Model", product.version(), "Master data correction"));
            assertThat(changed.categoryId()).isEqualTo(second.id());
            assertThat(changed.baseUnitCode()).isEqualTo("KG");
            assertThat(changed.sku()).isEqualTo(product.sku());
            var actions = jdbc.queryForList("SELECT action FROM business_audit_events WHERE resource_type='PRODUCT' AND resource_id=? ORDER BY occurred_at,id",
                    String.class, bytes(product.id()));
            assertThat(actions).containsExactlyInAnyOrder("CREATED", "UPDATED", "CATEGORY_REASSIGNED", "BASE_UNIT_CHANGED");
            assertThatThrownBy(() -> products.update(admin, product.id(), update(changed, "Stale", product.version())))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("changed");
        });
    }

    @Test
    void warehouseRolesAndAuditorsCannotMutateTheGlobalProductCatalogue() {
        rollback(() -> {
            Jwt inventory = principal("INVENTORY_MANAGER");
            Jwt auditor = principal("AUDITOR");
            assertThatThrownBy(() -> create(inventory, null, "Inventory denied", null, null))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> create(auditor, null, "Auditor denied", null, null))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        });
    }

    @Test
    void commercialValuesHaveIndependentPricesImmutableHistoryAndGlobalReadBoundary() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            Jwt inventory = principal("INVENTORY_MANAGER");
            Jwt procurement = principal("PROCUREMENT_MANAGER");
            Jwt sales = principal("SALES_MANAGER");
            Jwt auditor = principal("AUDITOR");
            Jwt warehouseStaff = principal("WAREHOUSE_STAFF");
            var product = create(admin, null, "Commercial product", null, "PCS");
            var cost = commercial.setPrice(admin, product.id(), new ProductCommercialService.PriceCommand("0", product.version(), "Free sample reference"), "PURCHASE_REFERENCE_COST");
            assertThat(cost.purchaseReferenceCost()).isEqualTo("0.000000");
            var selling = commercial.setPrice(admin, product.id(), new ProductCommercialService.PriceCommand("12.50", cost.version(), "Initial standard price"), "STANDARD_SELLING_PRICE");
            assertThat(selling.standardSellingPrice()).isEqualTo("12.500000");
            assertThat(commercial.priceHistory(admin, product.id())).hasSize(2)
                    .extracting(ProductCommercialService.PriceHistory::previousValue).containsExactly(null, null);
            assertThatThrownBy(() -> commercial.setPrice(admin, product.id(), new ProductCommercialService.PriceCommand("0", selling.version(), "Bad price"), "STANDARD_SELLING_PRICE"))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> commercial.get(inventory, product.id()))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> commercial.get(warehouseStaff, product.id()))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            grantGlobal(inventory,"INVENTORY_MANAGER");
            grantGlobal(procurement,"PROCUREMENT_MANAGER");
            grantGlobal(sales,"SALES_MANAGER");
            grantGlobal(auditor,"AUDITOR");
            var inventoryRead=commercial.get(inventory,product.id());
            assertThat(inventoryRead.purchaseReferenceCost()).isNull();
            assertThat(inventoryRead.standardSellingPrice()).isEqualTo("12.500000");
            var procurementRead=commercial.get(procurement,product.id());
            assertThat(procurementRead.purchaseReferenceCost()).isEqualTo("0.000000");
            assertThat(procurementRead.standardSellingPrice()).isNull();
            var salesRead=commercial.get(sales,product.id());
            assertThat(salesRead.purchaseReferenceCost()).isNull();
            assertThat(salesRead.standardSellingPrice()).isEqualTo("12.500000");
            var auditorRead=commercial.get(auditor,product.id());
            assertThat(auditorRead.purchaseReferenceCost()).isEqualTo("0.000000");
            assertThat(auditorRead.standardSellingPrice()).isEqualTo("12.500000");
            assertThatThrownBy(() -> commercial.setPrice(inventory,product.id(),new ProductCommercialService.PriceCommand("13.00",selling.version(),"Inventory manager cannot change selling price"),"STANDARD_SELLING_PRICE"))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThat(create(inventory,null,"Inventory managed product",null,null).sku()).startsWith("SF-");
        });
    }

    @Test
    void globalCommercialReadsCommitAndMaskEachPriceByCapability() {
        Jwt admin=principal("SUPER_ADMIN"),inventory=principal("INVENTORY_MANAGER"),
                procurement=principal("PROCUREMENT_MANAGER"),sales=principal("SALES_MANAGER"),auditor=principal("AUDITOR");
        var actors=List.of(admin,inventory,procurement,sales,auditor);
        UUID productId=null;
        try {
            var product=create(admin,null,"Committed commercial visibility",null,null);
            productId=product.id();
            var cost=commercial.setPrice(admin,product.id(),new ProductCommercialService.PriceCommand("8.25",product.version(),"Committed reference cost"),"PURCHASE_REFERENCE_COST");
            var selling=commercial.setPrice(admin,product.id(),new ProductCommercialService.PriceCommand("15.50",cost.version(),"Committed selling price"),"STANDARD_SELLING_PRICE");
            grantGlobal(inventory,"INVENTORY_MANAGER");
            grantGlobal(procurement,"PROCUREMENT_MANAGER");
            grantGlobal(sales,"SALES_MANAGER");
            grantGlobal(auditor,"AUDITOR");

            var inventoryRead=commercial.get(inventory,product.id());
            assertThat(inventoryRead.purchaseReferenceCost()).isNull();
            assertThat(inventoryRead.standardSellingPrice()).isEqualTo("15.500000");
            var procurementRead=commercial.get(procurement,product.id());
            assertThat(procurementRead.purchaseReferenceCost()).isEqualTo("8.250000");
            assertThat(procurementRead.standardSellingPrice()).isNull();
            var salesRead=commercial.get(sales,product.id());
            assertThat(salesRead.purchaseReferenceCost()).isNull();
            assertThat(salesRead.standardSellingPrice()).isEqualTo("15.500000");
            var auditorRead=commercial.get(auditor,product.id());
            assertThat(auditorRead.purchaseReferenceCost()).isEqualTo("8.250000");
            assertThat(auditorRead.standardSellingPrice()).isEqualTo("15.500000");
        } finally {
            cleanupCommittedCommercialFixture(productId,actors);
        }
    }

    @Test
    void barcodeConversionAndTaxConfigurationsUseHistoryAndProtectBaseUnit() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var product = create(admin, null, "Barcode and conversion", null, "PCS");
            String gtin13 = testGtin(product.id());
            var barcode = commercial.setBarcode(admin, product.id(), new ProductCommercialService.BarcodeCommand("GTIN", gtin13, product.version(), "Add primary GTIN"));
            assertThat(barcode.primaryBarcode()).isEqualTo(gtin13);
            assertThat(commercial.lookupBarcode(admin, "GTIN", gtin13).id()).isEqualTo(product.id());
            assertThat(commercial.lookupBarcode(admin, "GTIN", "0" + gtin13).id()).isEqualTo(product.id());
            var conversion = commercial.createConversion(admin, product.id(), new ProductCommercialService.ConversionCommand("BOX", "12", true, barcode.version(), null, "One box contains twelve pieces"));
            assertThat(conversion.factor()).isEqualTo("12.000000");
            assertThatThrownBy(() -> products.update(admin, product.id(), new ProductCatalogueService.UpdateProduct(
                    product.name(), null, "BOX", product.description(), product.brand(), product.manufacturer(),
                    product.modelNumber(), conversion.productVersion(), "Attempt incompatible base unit change")))
                    .isInstanceOf(ResponseStatusException.class);
            var tax = commercial.setTax(admin, product.id(), new ProductCommercialService.TaxCommand("TAXABLE", "18", "0123", conversion.productVersion(), "Configure classification"));
            assertThat(tax.gstRate()).isEqualTo("18.0000");
            assertThat(tax.hsn()).isEqualTo("0123");
            assertThat(commercial.configurationHistory(admin, product.id())).hasSize(3);
        });
    }

    @Test
    void barcodeUniquenessIncludesArchivedProductsAndArchivedConfigurationIsReadOnly() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var first = create(admin, null, "Archived barcode owner", null, "PCS");
            var barcode = commercial.setBarcode(admin, first.id(), new ProductCommercialService.BarcodeCommand("INTERNAL", "00001-A", first.version(), "Assign internal identifier"));
            var archived = products.archive(admin, first.id(), command(barcode.version(), "Retire item"));
            var second = create(admin, null, "Duplicate barcode attempt", null, "PCS");
            assertThatThrownBy(() -> commercial.setBarcode(admin, second.id(), new ProductCommercialService.BarcodeCommand("INTERNAL", "00001-A", second.version(), "Duplicate identifier")))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("already assigned");
            assertThatThrownBy(() -> commercial.setBarcode(admin, archived.id(), new ProductCommercialService.BarcodeCommand(null, null, archived.version(), "Archived edits denied")))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Archived");
            assertThat(commercial.lookupBarcode(admin, "INTERNAL", "00001-A").status()).isEqualTo("ARCHIVED");
        });
    }

    @Test
    void canonicalGtinUniquenessIncludesArchivedProductsAndAllowsEquivalentUpdateOnSameProduct() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var first = create(admin, null, "GTIN owner", null, "PCS");
            String gtin13 = testGtin(first.id());
            String gtin14 = "0" + gtin13;
            var assigned = commercial.setBarcode(admin, first.id(), new ProductCommercialService.BarcodeCommand("GTIN", gtin13, first.version(), "Assign GTIN-13"));
            var equivalentUpdate = commercial.setBarcode(admin, first.id(), new ProductCommercialService.BarcodeCommand("GTIN", gtin14, assigned.version(), "Use GTIN-14 notation"));
            assertThat(equivalentUpdate.primaryBarcode()).isEqualTo(gtin14);
            assertThat(commercial.lookupBarcode(admin, "GTIN", gtin13).id()).isEqualTo(first.id());
            var archived = products.archive(admin, first.id(), command(equivalentUpdate.version(), "Retire GTIN owner"));
            var second = create(admin, null, "Equivalent duplicate", null, "PCS");
            assertThatThrownBy(() -> commercial.setBarcode(admin, second.id(), new ProductCommercialService.BarcodeCommand("GTIN", gtin13, second.version(), "Duplicate canonical GTIN")))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("already assigned");
            assertThatThrownBy(() -> jdbc.update("UPDATE products SET primary_barcode=?,primary_barcode_type='GTIN' WHERE id=?", gtin13, bytes(second.id())))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(commercial.lookupBarcode(admin, "GTIN", gtin14).status()).isEqualTo("ARCHIVED");
            assertThat(archived.status()).isEqualTo(ProductStatus.ARCHIVED);

            var shorter = create(admin, null, "Short GTIN owner", null, "PCS");
            String gtin8 = testGtin(shorter.id(), 7);
            var shortAssigned = commercial.setBarcode(admin, shorter.id(), new ProductCommercialService.BarcodeCommand("GTIN", gtin8, shorter.version(), "Assign GTIN-8"));
            String gtin14From8 = "0".repeat(6) + gtin8;
            assertThat(commercial.lookupBarcode(admin, "GTIN", gtin14From8).id()).isEqualTo(shorter.id());
            var shortDuplicate = create(admin, null, "Padded GTIN duplicate", null, "PCS");
            assertThatThrownBy(() -> commercial.setBarcode(admin, shortDuplicate.id(), new ProductCommercialService.BarcodeCommand("GTIN", gtin14From8, shortDuplicate.version(), "Duplicate padded GTIN-8")))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("already assigned");
        });
    }

    @Test
    void gstBoundaryAndDatabaseConstraintRejectRatesAboveOneHundredWithoutHistory() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var product = create(admin, null, "GST boundary product", null, "PCS");
            var maximum = commercial.setTax(admin, product.id(), new ProductCommercialService.TaxCommand("TAXABLE", "100.0000", "0123", product.version(), "Maximum configured rate"));
            assertThat(maximum.gstRate()).isEqualTo("100.0000");
            int historyBefore = commercial.configurationHistory(admin, product.id()).size();
            List<String> auditBefore = businessAuditActions("PRODUCT", product.id());
            for (String invalid : List.of("100.0001", "999.9999", "-0.0001", "18.00001")) {
                assertThatThrownBy(() -> commercial.setTax(admin, product.id(), new ProductCommercialService.TaxCommand("TAXABLE", invalid, "0123", maximum.version(), "Rejected boundary")))
                        .isInstanceOf(IllegalArgumentException.class);
            }
            assertThat(commercial.configurationHistory(admin, product.id())).hasSize(historyBefore);
            assertThat(businessAuditActions("PRODUCT", product.id())).containsExactlyElementsOf(auditBefore);
            assertThatThrownBy(() -> jdbc.update("UPDATE products SET gst_rate=100.0001 WHERE id=?", bytes(product.id())))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThatThrownBy(() -> jdbc.update("UPDATE products SET tax_treatment='NIL_RATED',gst_rate=1 WHERE id=?", bytes(product.id())))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(commercial.setTax(admin, product.id(), new ProductCommercialService.TaxCommand("NIL_RATED", "0", null, maximum.version(), "Nil-rated" )).gstRate()).isEqualTo("0.0000");
        });
    }

    @Test
    void concurrentEquivalentGtinAssignmentsAllowExactlyOneProductOwner() throws Exception {
        Object[] fixture = new TransactionTemplate(transactions).execute(status -> {
            Jwt admin = principal("SUPER_ADMIN");
            var one = create(admin, null, "Concurrent GTIN one", null, "PCS");
            var two = create(admin, null, "Concurrent GTIN two", null, "PCS");
            return new Object[] { admin, one, two };
        });
        Jwt admin = (Jwt) fixture[0];
        var one = (ProductCatalogueService.ProductResponse) fixture[1];
        var two = (ProductCatalogueService.ProductResponse) fixture[2];
        try (var pool = Executors.newFixedThreadPool(2)) {
            var barrier = new CyclicBarrier(2);
            String gtin13 = testGtin(one.id());
            var first = pool.submit(() -> assignEquivalentGtin(barrier, admin, one, gtin13));
            var second = pool.submit(() -> assignEquivalentGtin(barrier, admin, two, "0" + gtin13));
            assertThat(List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
    }

    private boolean assignEquivalentGtin(CyclicBarrier barrier, Jwt admin,
                                         ProductCatalogueService.ProductResponse product, String barcode) throws Exception {
        barrier.await(10, TimeUnit.SECONDS);
        try {
            commercial.setBarcode(admin, product.id(), new ProductCommercialService.BarcodeCommand(
                    "GTIN", barcode, product.version(), "Concurrent equivalent GTIN test"));
            return true;
        } catch (ResponseStatusException conflict) { return false; }
    }

    private static String testGtin(UUID id) { return testGtin(id, 12); }

    private static String testGtin(UUID id, int dataLength) {
        long modulus = (long) Math.pow(10, dataLength);
        String data = String.format(java.util.Locale.ROOT, "%0" + dataLength + "d", Math.floorMod(id.getLeastSignificantBits(), modulus));
        int sum = 0;
        for (int i = data.length() - 1, weight = 3; i >= 0; i--, weight = 4 - weight)
            sum += (data.charAt(i) - '0') * weight;
        return data + ((10 - sum % 10) % 10);
    }

    @Test
    void concurrentPriceChangesAndBaseUnitConversionRaceSerializeOnProductVersion() throws Exception {
        Object[] fixture = new TransactionTemplate(transactions).execute(status -> {
            Jwt admin = principal("SUPER_ADMIN");
            var product = create(admin, null, "Commercial race product", null, "PCS");
            return new Object[] { admin, product };
        });
        Jwt admin = (Jwt) fixture[0];
        var product = (ProductCatalogueService.ProductResponse) fixture[1];
        try (var pool = Executors.newFixedThreadPool(2)) {
            var barrier = new CyclicBarrier(2);
            var one = pool.submit(() -> concurrentPrice(barrier, admin, product.id(), product.version(), "4.00"));
            var two = pool.submit(() -> concurrentPrice(barrier, admin, product.id(), product.version(), "5.00"));
            assertThat(List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        }

        var current = commercial.get(admin, product.id());
        try (var pool = Executors.newFixedThreadPool(2)) {
            var barrier = new CyclicBarrier(2);
            long version = current.version();
            var conversion = pool.submit(() -> concurrentConversion(barrier, admin, product.id(), version));
            var unitChange = pool.submit(() -> concurrentBaseUnitChange(barrier, admin, product.id(), version));
            assertThat(List.of(conversion.get(30, TimeUnit.SECONDS), unitChange.get(30, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        }
    }

    private boolean concurrentPrice(CyclicBarrier barrier, Jwt admin, UUID id, long version, String value) throws Exception {
        barrier.await(10, TimeUnit.SECONDS);
        try { commercial.setPrice(admin,id,new ProductCommercialService.PriceCommand(value,version,"Concurrent price test"),"STANDARD_SELLING_PRICE"); return true; }
        catch (ResponseStatusException conflict) { return false; }
    }

    private boolean concurrentConversion(CyclicBarrier barrier, Jwt admin, UUID id, long version) throws Exception {
        barrier.await(10, TimeUnit.SECONDS);
        try { commercial.createConversion(admin,id,new ProductCommercialService.ConversionCommand("BOX","12",true,version,null,"Race conversion")); return true; }
        catch (ResponseStatusException | IllegalArgumentException conflict) { return false; }
    }

    private boolean concurrentBaseUnitChange(CyclicBarrier barrier, Jwt admin, UUID id, long version) throws Exception {
        barrier.await(10, TimeUnit.SECONDS);
        try { products.update(admin,id,new ProductCatalogueService.UpdateProduct("Commercial race product",null,"BOX",null,null,null,null,version,"Race base-unit change")); return true; }
        catch (ResponseStatusException conflict) { return false; }
    }

    @Test
    void listSearchFilteringAndPaginationUseStableProductFields() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var category = categories.create(admin,
                    new CategoryCatalogueService.CreateCategory("SEARCH-ROOT", "Search", null, null));
            String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
            var one = products.create(admin, new ProductCatalogueService.CreateProduct("MANUAL-" + suffix,
                    "Garden tomato " + suffix, category.id(), "PCS", null, "Acme " + suffix, null, null));
            var two = products.create(admin, new ProductCatalogueService.CreateProduct(null,
                    "Garden basil " + suffix, category.id(), "KG", null, "Acme " + suffix, null, null));
            var found = products.list(admin, new ProductCatalogueService.ProductFilter(suffix, category.id(), "PCS",
                    ProductStatus.DRAFT, 0, 25));
            assertThat(found.items()).extracting(ProductCatalogueService.ProductResponse::id).containsExactly(one.id());
            var page = products.list(admin, new ProductCatalogueService.ProductFilter(suffix, null, null,
                    ProductStatus.DRAFT, 0, 1));
            assertThat(page.items()).hasSize(1);
            assertThat(page.total()).isEqualTo(2);
            assertThat(two.status()).isEqualTo(ProductStatus.DRAFT);
        });
    }

    @Test
    void concurrentAutomaticSkuAllocationsAreUniqueAndMonotonic() throws Exception {
        Jwt[] admins = new TransactionTemplate(transactions).execute(status -> new Jwt[] {
                principal("SUPER_ADMIN"), principal("SUPER_ADMIN")
        });
        try (var pool = Executors.newFixedThreadPool(2)) {
            var barrier = new CyclicBarrier(2);
            var first = pool.submit(() -> concurrentCreate(barrier, admins[0], "Concurrent SKU A"));
            var second = pool.submit(() -> concurrentCreate(barrier, admins[1], "Concurrent SKU B"));
            List<String> skus = List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
            assertThat(skus).doesNotHaveDuplicates().allMatch(sku -> sku.matches("SF-[0-9]{6,}"));
            List<Long> numbers = skus.stream().map(sku -> Long.parseLong(sku.substring(3))).sorted().toList();
            assertThat(numbers.get(1) - numbers.get(0)).isEqualTo(1L);
        }
    }

    @Test
    void productActivationAndCategoryDeactivationSerializeOnSharedHierarchyGuard() throws Exception {
        Object[] fixture = new TransactionTemplate(transactions).execute(status -> {
            Jwt admin = principal("SUPER_ADMIN");
            String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
            var category = categories.create(admin, new CategoryCatalogueService.CreateCategory("RACE-" + suffix, "Race category " + suffix, null, null));
            var product = create(admin, null, "Race product", category.id(), "PCS");
            return new Object[] { admin, category, product };
        });
        Jwt admin = (Jwt) fixture[0];
        var category = (CategoryCatalogueService.CategoryResponse) fixture[1];
        var product = (ProductCatalogueService.ProductResponse) fixture[2];
        try (var pool = Executors.newFixedThreadPool(2)) {
            var barrier = new CyclicBarrier(2);
            var activate = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                try { products.activate(admin, product.id(), command(product.version(), "Concurrent activation")); return true; }
                catch (ResponseStatusException conflict) { return false; }
            });
            var deactivate = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                try { categories.deactivate(admin, category.id(),
                        new CategoryCatalogueService.LifecycleCommand(category.version(), "Concurrent deactivation")); return true; }
                catch (ResponseStatusException conflict) { return false; }
            });
            assertThat(List.of(activate.get(30, TimeUnit.SECONDS), deactivate.get(30, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
        var finalProduct = products.get(admin, product.id());
        var finalCategory = categories.get(admin, category.id());
        assertThat(finalProduct.status() == ProductStatus.ACTIVE && finalCategory.status() != CategoryStatus.ACTIVE).isFalse();
    }

    @Test
    void concurrentActiveProductReassignmentAndCategoryDeactivationCommitOnlyOneValidOutcome() throws Exception {
        Object[] fixture = new TransactionTemplate(transactions).execute(status -> {
            String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
            Jwt reassignmentAdmin = principal("SUPER_ADMIN");
            Jwt lifecycleAdmin = principal("SUPER_ADMIN");
            var source = categories.create(reassignmentAdmin,
                    new CategoryCatalogueService.CreateCategory("RACE-SRC-" + suffix, "Race source " + suffix, null, null));
            var target = categories.create(reassignmentAdmin,
                    new CategoryCatalogueService.CreateCategory("RACE-DST-" + suffix, "Race target " + suffix, null, null));
            var product = create(reassignmentAdmin, null, "Race reassignment " + suffix, source.id(), "PCS");
            product = products.activate(reassignmentAdmin, product.id(), command(product.version(), "Activate for reassignment"));
            return new Object[] { reassignmentAdmin, lifecycleAdmin, source, target, product,
                    businessAuditActions("PRODUCT", product.id()), businessAuditActions("CATEGORY", target.id()) };
        });
        Jwt reassignmentAdmin = (Jwt) fixture[0];
        Jwt lifecycleAdmin = (Jwt) fixture[1];
        var source = (CategoryCatalogueService.CategoryResponse) fixture[2];
        var target = (CategoryCatalogueService.CategoryResponse) fixture[3];
        var product = (ProductCatalogueService.ProductResponse) fixture[4];
        @SuppressWarnings("unchecked") List<String> productAuditBefore = (List<String>) fixture[5];
        @SuppressWarnings("unchecked") List<String> categoryAuditBefore = (List<String>) fixture[6];

        boolean reassignmentSucceeded;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var barrier = new CyclicBarrier(2);
            var reassignment = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                try {
                    products.update(reassignmentAdmin, product.id(), new ProductCatalogueService.UpdateProduct(
                            product.name(), target.id(), product.baseUnitCode(), product.description(), product.brand(),
                            product.manufacturer(), product.modelNumber(), product.version(), "Concurrent category reassignment"));
                    return new ConcurrentChange(true, null);
                } catch (ResponseStatusException conflict) {
                    return new ConcurrentChange(false, conflict.getReason());
                }
            });
            var deactivation = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                try {
                    categories.deactivate(lifecycleAdmin, target.id(),
                            new CategoryCatalogueService.LifecycleCommand(target.version(), "Concurrent category deactivation"));
                    return new ConcurrentChange(true, null);
                } catch (ResponseStatusException conflict) {
                    return new ConcurrentChange(false, conflict.getReason());
                }
            });
            ConcurrentChange reassignmentResult = reassignment.get(30, TimeUnit.SECONDS);
            ConcurrentChange deactivationResult = deactivation.get(30, TimeUnit.SECONDS);
            assertThat(reassignmentResult.succeeded()).isNotEqualTo(deactivationResult.succeeded());
            ConcurrentChange expectedConflict = reassignmentResult.succeeded() ? deactivationResult : reassignmentResult;
            assertThat(expectedConflict.reason()).containsAnyOf("Active products", "active category");
            reassignmentSucceeded = reassignmentResult.succeeded();
        }

        var finalProduct = products.get(reassignmentAdmin, product.id());
        var finalTarget = categories.get(reassignmentAdmin, target.id());
        var finalAssignedCategory = categories.get(reassignmentAdmin, finalProduct.categoryId());
        assertThat(finalProduct.status()).isEqualTo(ProductStatus.ACTIVE);
        assertThat(finalAssignedCategory.status()).isEqualTo(CategoryStatus.ACTIVE);
        assertThat(finalProduct.categoryId().equals(target.id())).isEqualTo(reassignmentSucceeded);

        List<String> productAuditAfter = businessAuditActions("PRODUCT", product.id());
        List<String> categoryAuditAfter = businessAuditActions("CATEGORY", target.id());
        if (finalProduct.categoryId().equals(target.id())) {
            assertThat(finalTarget.status()).isEqualTo(CategoryStatus.ACTIVE);
            assertThat(productAuditAfter).hasSize(productAuditBefore.size() + 2)
                    .contains("UPDATED", "CATEGORY_REASSIGNED");
            assertThat(categoryAuditAfter).containsExactlyElementsOf(categoryAuditBefore);
        } else {
            assertThat(finalTarget.status()).isEqualTo(CategoryStatus.INACTIVE);
            assertThat(productAuditAfter).containsExactlyElementsOf(productAuditBefore);
            assertThat(categoryAuditAfter).hasSize(categoryAuditBefore.size() + 1).contains("DEACTIVATED");
        }
    }

    private String concurrentCreate(CyclicBarrier barrier, Jwt admin, String name) throws Exception {
        barrier.await(10, TimeUnit.SECONDS);
        return products.create(admin, new ProductCatalogueService.CreateProduct(null, name + " " + UUID.randomUUID(),
                null, null, null, null, null, null)).sku();
    }

    private ProductCatalogueService.ProductResponse create(Jwt admin, String sku, String name, UUID categoryId, String unit) {
        return products.create(admin, new ProductCatalogueService.CreateProduct(sku, name, categoryId, unit,
                null, null, null, null));
    }

    private List<String> businessAuditActions(String resourceType, UUID resourceId) {
        return jdbc.queryForList("SELECT action FROM business_audit_events WHERE resource_type=? AND resource_id=? ORDER BY occurred_at,id",
                String.class, resourceType, bytes(resourceId));
    }

    private static ProductCatalogueService.UpdateProduct update(ProductCatalogueService.ProductResponse current,
                                                                  String name, long version) {
        return new ProductCatalogueService.UpdateProduct(name, current.categoryId(), current.baseUnitCode(),
                current.description(), current.brand(), current.manufacturer(), current.modelNumber(), version, null);
    }

    private static ProductCatalogueService.LifecycleCommand command(long version, String reason) {
        return new ProductCatalogueService.LifecycleCommand(version, reason);
    }

    private record ConcurrentChange(boolean succeeded, String reason) { }

    private void rollback(Runnable work) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> { work.run(); status.setRollbackOnly(); });
    }

    private Jwt principal(String role) {
        UUID id = UUID.randomUUID();
        String employeeCode = "SF-" + id.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id, employee_code, email, first_name, lifecycle_status) VALUES (?,?,?,?, 'ACTIVE')",
                bytes(id), employeeCode, id + "@stockflow.test", "Product test");
        if ("SUPER_ADMIN".equals(role)) {
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES (?,?,'SUPER_ADMIN')",
                    bytes(UUID.randomUUID()), bytes(id));
        } else {
            UUID warehouse = UUID.randomUUID();
            jdbc.update("INSERT INTO warehouses(id, warehouse_code, name) VALUES (?,?,?)", bytes(warehouse),
                    "WH-" + warehouse.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT), "Product test warehouse");
            UUID assignment = UUID.randomUUID();
            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES (?,?,?)",
                    bytes(assignment), bytes(id), bytes(warehouse));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES (?,?,?,?,?)",
                    bytes(UUID.randomUUID()), bytes(id), role, bytes(assignment), bytes(warehouse));
        }
        UUID session = UUID.randomUUID();
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at) VALUES (?,?,0,CURRENT_TIMESTAMP(6) + INTERVAL 8 HOUR)",
                bytes(session), bytes(id));
        return Jwt.withTokenValue("test-principal").header("alg", "RS256").subject(id.toString())
                .claim("sid", session.toString()).claim("authorization_version", 0L).build();
    }

    private void grantGlobal(Jwt principal,String role) {
        UUID id=UUID.fromString(principal.getSubject());
        jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,?,?)",
                bytes(UUID.randomUUID()),bytes(id),role,bytes(id));
    }

    private void cleanupCommittedCommercialFixture(UUID product,List<Jwt> actors) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            List<UUID> ids=actors.stream().map(actor->UUID.fromString(actor.getSubject())).toList();
            List<byte[]> warehouses=new ArrayList<>();
            for(UUID id:ids) jdbc.query("SELECT warehouse_id FROM employee_warehouse_assignments WHERE employee_id=?",(rs,n)->rs.getBytes(1),bytes(id)).forEach(warehouses::add);
            if(product!=null) {
                jdbc.update("DELETE FROM product_price_history WHERE product_id=?",bytes(product));
                jdbc.update("DELETE FROM product_configuration_history WHERE product_id=?",bytes(product));
                jdbc.update("DELETE FROM business_audit_events WHERE resource_type='PRODUCT' AND resource_id=?",bytes(product));
                jdbc.update("DELETE FROM products WHERE id=?",bytes(product));
            }
            for(UUID id:ids) jdbc.update("DELETE FROM business_audit_events WHERE actor_employee_id=?",bytes(id));
            for(UUID id:ids) jdbc.update("DELETE FROM employee_global_grants WHERE employee_id=?",bytes(id));
            for(UUID id:ids) jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id=?",bytes(id));
            for(UUID id:ids) jdbc.update("DELETE FROM employee_warehouse_assignments WHERE employee_id=?",bytes(id));
            for(UUID id:ids) jdbc.update("DELETE FROM authentication_sessions WHERE employee_id=?",bytes(id));
            for(byte[] warehouse:warehouses) jdbc.update("DELETE FROM warehouses WHERE id=?",warehouse);
            for(UUID id:ids) jdbc.update("DELETE FROM employees WHERE id=?",bytes(id));
        });
    }

    private static byte[] bytes(UUID id) {
        return id == null ? null : ByteBuffer.allocate(16).putLong(id.getMostSignificantBits())
                .putLong(id.getLeastSignificantBits()).array();
    }
}
