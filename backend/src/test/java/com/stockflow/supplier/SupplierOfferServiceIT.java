package com.stockflow.supplier;

import com.stockflow.catalogue.ProductCatalogueService;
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
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class SupplierOfferServiceIT {
    @Autowired SupplierOfferService offers;
    @Autowired SupplierCatalogueService suppliers;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired SupplierOfferDependencyService offerDependencies;
    @Autowired ProductCatalogueService products;
    @Autowired Clock clock;

    @Test void permitsMultipleSuppliersAndPurchaseUnitsButRejectsDuplicateSupplierProductUnit() {
        inRollback(f -> {
            var firstBox=create(f,f.supplierId(),"BOX","5","2");
            var firstPiece=create(f,f.supplierId(),"PCS","1","1");
            var secondBox=create(f,f.secondSupplierId(),"BOX","1","1");
            assertThat(firstBox.conversionFactor()).isEqualTo("12.000000");
            assertThat(firstPiece.conversionFactor()).isEqualTo("1.000000");
            assertThat(secondBox.supplierId()).isEqualTo(f.secondSupplierId());
            assertThatThrownBy(()->create(f,f.supplierId(),"BOX","2","1"))
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(e->assertThat(((ResponseStatusException)e).getStatusCode().value()).isEqualTo(409));
            assertThat(offers.search(f.manager(),null,f.supplierId(),f.productId(),null,0,25).totalElements()).isEqualTo(2);
        });
    }

    @Test void explicitGlobalProcurementCanActivateAndAuditorCanReadButCannotMutate() {
        inRollback(f -> {
            var offer=create(f,f.supplierId(),"BOX","5","2");
            var active=offers.activate(f.manager(),offer.id(),new SupplierOfferService.VersionedReason(offer.version(),"Enable approved supplier pack"));
            assertThat(active.lifecycleStatus()).isEqualTo("ACTIVE");
            assertThat(offers.get(f.auditor(),offer.id()).supplierProductCode()).isEqualTo("SUP-BOX");
            assertThatThrownBy(()->offers.deactivate(f.auditor(),offer.id(),new SupplierOfferService.VersionedReason(active.version(),"Unauthorized")))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(()->offers.get(f.inventory(),offer.id())).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(()->offers.create(f.warehouseOnly(),new SupplierOfferService.CreateOfferInput(f.supplierId(),f.productId(),"PCS",null,null,BigDecimal.ONE,BigDecimal.ONE,null)))
                    .isInstanceOf(AccessDeniedException.class);
        });
    }

    @Test void quotationReplacementPreservesVersionsAndExpiredCurrentNeverFallsBack() {
        inRollback(f -> {
            var offer=offers.activate(f.manager(),create(f,f.supplierId(),"BOX","5","2").id(),new SupplierOfferService.VersionedReason(0L,"Activate offer"));
            var first=offers.replaceQuotation(f.manager(),offer.id(),new SupplierOfferService.QuotationInput("SUP-QUOTE-1",new BigDecimal("100.250000"),"TAX_INCLUSIVE",null,"Original quoted amount",offer.version(),"Initial quotation"));
            var afterFirst=offers.get(f.manager(),offer.id());
            var second=offers.replaceQuotation(f.manager(),offer.id(),new SupplierOfferService.QuotationInput("SUP-QUOTE-2",new BigDecimal("110.125000"),"TAX_EXCLUSIVE",null,"Replacement amount",afterFirst.version(),"Supplier updated price"));
            assertThat(second.quotationVersion()).isEqualTo(first.quotationVersion()+1);
            assertThat(second.priceBasis()).isEqualTo("TAX_EXCLUSIVE");
            assertThat(offers.quotationHistory(f.manager(),offer.id())).extracting(SupplierOfferService.QuotationResponse::id)
                    .containsExactly(second.id(),first.id());
            setQuotationTimes(second.id(),clock.instant().plusSeconds(10));
            assertThat(offers.evaluate(f.manager(),offer.id(),null).blockers()).extracting(SupplierOfferService.EligibilityBlocker::code)
                    .doesNotContain("CURRENT_QUOTATION_EXPIRED");
            setQuotationTimes(second.id(),clock.instant().truncatedTo(ChronoUnit.MICROS));
            assertThat(offers.currentQuotation(f.manager(),offer.id()).expired()).isTrue();
            assertThat(offers.evaluate(f.manager(),offer.id(),null).blockers()).extracting(SupplierOfferService.EligibilityBlocker::code)
                    .contains("CURRENT_QUOTATION_EXPIRED");
            assertThat(offers.get(f.manager(),offer.id()).currentQuotationId()).isEqualTo(second.id());
        });
    }

    @Test void replacingAnExpiredPreferredQuotationDoesNotRestoreItsHistoricalSelection() {
        inRollback(f -> {
            var draft=create(f,f.supplierId(),"BOX","5","2");
            var active=offers.activate(f.manager(),draft.id(),new SupplierOfferService.VersionedReason(draft.version(),"Activate offer"));
            var quote=offers.replaceQuotation(f.manager(),active.id(),new SupplierOfferService.QuotationInput(null,new BigDecimal("100.00"),"TAX_EXCLUSIVE",null,null,active.version(),"Initial quotation"));
            offers.setPreferred(f.manager(),f.productId(),new SupplierOfferService.PreferredInput(active.id(),0L,"Explicit preferred offer"));
            expireQuotation(quote.id());

            assertThat(offers.evaluate(f.manager(),active.id(),null).blockers()).extracting(SupplierOfferService.EligibilityBlocker::code).contains("CURRENT_QUOTATION_EXPIRED");
            var expiredOffer=offers.get(f.manager(),active.id());
            var replacement=offers.replaceQuotation(f.manager(),active.id(),new SupplierOfferService.QuotationInput(null,new BigDecimal("101.00"),"TAX_EXCLUSIVE",null,null,expiredOffer.version(),"Replace expired quotation"));

            assertThat(replacement.quotationVersion()).isEqualTo(quote.quotationVersion()+1);
            assertThat(offers.preferred(f.manager(),f.productId()).persistedSelection()).isTrue();
            assertThat(offers.preferred(f.manager(),f.productId()).selectionActive()).isFalse();
            assertThat(offers.preferred(f.manager(),f.productId()).effective()).isFalse();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_preferred_offer_history WHERE product_id=? AND action='INVALIDATED' AND reason='The selected quotation expired before replacement.'",Integer.class,bytes(f.productId()))).isEqualTo(1);
        });
    }

    @Test void recommendedQuantityUsesPinnedConversionMoqAndZeroBasedIncrement() {
        inRollback(f -> {
            var draft=create(f,f.supplierId(),"BOX","5","2");
            var active=offers.activate(f.manager(),draft.id(),new SupplierOfferService.VersionedReason(draft.version(),"Activate pack offer"));
            var quoted=offers.replaceQuotation(f.manager(),active.id(),new SupplierOfferService.QuotationInput(null,new BigDecimal("12.50"),"TAX_EXCLUSIVE",null,null,active.version(),"Initial quotation"));
            var check=offers.evaluate(f.manager(),active.id(),new BigDecimal("65"));
            assertThat(check.eligible()).isTrue();
            var recommendation=offers.recommend(f.manager(),active.id(),new BigDecimal("65"));
            assertThat(recommendation.requiredBaseQuantity()).isEqualTo("65");
            assertThat(recommendation.recommendedPurchaseQuantity()).isEqualTo("6");
            assertThat(recommendation.purchaseUnit()).isEqualTo("BOX");
            assertThat(recommendation.conversionFactor()).isEqualTo("12.000000");
            assertThat(recommendation.resultingBaseQuantity()).isEqualTo("72");
            assertThat(recommendation.additionalBaseQuantity()).isEqualTo("7");
            assertThat(quoted.conversionVersion()).isEqualTo(0L);
        });
    }

    @Test void preferenceIsExplicitAndSupplierSuspensionInvalidatesWithoutRestoring() {
        inRollback(f -> {
            var draft=create(f,f.supplierId(),"BOX","5","2");
            var active=offers.activate(f.manager(),draft.id(),new SupplierOfferService.VersionedReason(draft.version(),"Activate pack"));
            offers.replaceQuotation(f.manager(),active.id(),new SupplierOfferService.QuotationInput(null,new BigDecimal("12.50"),"TAX_EXCLUSIVE",null,null,active.version(),"Current quotation"));
            var preferred=offers.setPreferred(f.manager(),f.productId(),new SupplierOfferService.PreferredInput(active.id(),0L,"Selected by procurement"));
            assertThat(preferred.persistedSelection()).isTrue(); assertThat(preferred.effective()).isTrue();
            var supplier=suppliers.get(f.manager(),f.supplierId());
            suppliers.transition(f.manager(),f.supplierId(),supplier.version(),"suspend","Supplier compliance hold");
            var invalidated=offers.preferred(f.manager(),f.productId());
            assertThat(invalidated.persistedSelection()).isTrue(); assertThat(invalidated.selectionActive()).isFalse(); assertThat(invalidated.effective()).isFalse();
            var suspended=suppliers.get(f.manager(),f.supplierId());
            suppliers.transition(f.manager(),f.supplierId(),suspended.version(),"reinstate","Compliance hold released");
            assertThat(offers.preferred(f.manager(),f.productId()).effective()).isFalse();
            assertThat(offers.get(f.manager(),active.id()).lifecycleStatus()).isEqualTo("INACTIVE");
        });
    }

    @Test void supplierArchivalIsBlockedWhileAnActiveOfferRemains() {
        inRollback(f -> {
            var active=offers.activate(f.manager(),create(f,f.supplierId(),"BOX","5","2").id(),new SupplierOfferService.VersionedReason(0L,"Activate archival dependency"));
            jdbc.update("UPDATE suppliers SET lifecycle_status='SUSPENDED',version=version+1 WHERE id=?",bytes(f.supplierId()));
            var suspended=suppliers.get(f.manager(),f.supplierId());
            assertThatThrownBy(()->suppliers.transition(f.manager(),f.supplierId(),suspended.version(),"archive","Attempt with active offer"))
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(e->assertThat(((ResponseStatusException)e).getStatusCode().value()).isEqualTo(409));
            assertThat(suppliers.get(f.manager(),f.supplierId()).lifecycleStatus()).isEqualTo("SUSPENDED");
            assertThat(offers.get(f.manager(),active.id()).lifecycleStatus()).isEqualTo("ACTIVE");
        });
    }

    @Test void conversionRevisionDeactivatesOfferAndPreservesQuotationSnapshot() {
        inRollback(f -> {
            var draft=create(f,f.supplierId(),"BOX","5","2");
            var active=offers.activate(f.manager(),draft.id(),new SupplierOfferService.VersionedReason(draft.version(),"Activate pack"));
            var quotation=offers.replaceQuotation(f.manager(),active.id(),new SupplierOfferService.QuotationInput(null,new BigDecimal("12.50"),"TAX_EXCLUSIVE",null,null,active.version(),"Current quotation"));
            jdbc.update("UPDATE product_unit_conversions SET conversion_factor=10.000000,version=version+1 WHERE id=?",bytes(f.conversionId()));
            offerDependencies.conversionChanged(f.productId(),f.conversionId(),UUID.fromString(f.inventory().getSubject()),"GLOBAL:INVENTORY_MANAGER","Package changed");
            assertThat(offers.get(f.manager(),active.id()).lifecycleStatus()).isEqualTo("INACTIVE");
            assertThat(offers.currentQuotation(f.manager(),active.id()).conversionFactor()).isEqualTo("12.000000");
            assertThat(offers.currentQuotation(f.manager(),active.id()).id()).isEqualTo(quotation.id());
            assertThat(offers.evaluate(f.manager(),active.id(),null).blockers()).extracting(SupplierOfferService.EligibilityBlocker::code)
                    .contains("OFFER_NOT_ACTIVE");
        });
    }

    @Test void productArchivalDeactivatesOffersAndInvalidatesPreferenceAndBaseUnitChangeKeepsOfferHistoryStable() {
        inRollback(f -> {
            var offer=create(f,f.supplierId(),"BOX","5","2");
            var active=offers.activate(f.manager(),offer.id(),new SupplierOfferService.VersionedReason(offer.version(),"Activate for product lifecycle"));
            offers.replaceQuotation(f.manager(),active.id(),new SupplierOfferService.QuotationInput(null,new BigDecimal("12.50"),"TAX_EXCLUSIVE",null,null,active.version(),"Current quotation"));
            offers.setPreferred(f.manager(),f.productId(),new SupplierOfferService.PreferredInput(active.id(),0L,"Preferred pack"));
            var product=products.get(f.inventory(),f.productId());
            var inactive=products.deactivate(f.inventory(),product.id(),new ProductCatalogueService.LifecycleCommand(product.version(),"Product temporarily unavailable"));
            assertThat(offers.preferred(f.manager(),f.productId()).effective()).isFalse();
            var archived=products.archive(f.inventory(),inactive.id(),new ProductCatalogueService.LifecycleCommand(inactive.version(),"Product retired"));
            assertThat(archived.status().name()).isEqualTo("ARCHIVED");
            assertThat(offers.get(f.manager(),active.id()).lifecycleStatus()).isEqualTo("INACTIVE");
            assertThat(offers.currentQuotation(f.manager(),active.id()).id()).isNotNull();

            UUID simple=UUID.randomUUID(); String suffix=simple.toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
            jdbc.update("INSERT INTO products(id,sku,product_name,category_id,base_unit_code,lifecycle_status,tax_treatment,gst_rate,hsn_code) VALUES(?,?,?,?,'PCS','ACTIVE','TAXABLE',18.0000,'1234')",bytes(simple),"BASE-"+suffix,"Base-unit guard product",bytes(f.categoryId()));
            var baseOffer=offers.create(f.manager(),new SupplierOfferService.CreateOfferInput(f.supplierId(),simple,"PCS",null,null,BigDecimal.ONE,BigDecimal.ONE,null));
            var before=products.get(f.inventory(),simple);
            assertThatThrownBy(()->products.update(f.inventory(),simple,new ProductCatalogueService.UpdateProduct(before.name(),before.categoryId(),"KG",before.description(),before.brand(),before.manufacturer(),before.modelNumber(),before.version(),"Cannot reinterpret supplier history")))
                    .isInstanceOf(ResponseStatusException.class);
            assertThat(offers.get(f.manager(),baseOffer.id()).purchaseUnit()).isEqualTo("PCS");
        });
    }

    private SupplierOfferService.OfferResponse create(Fixture f,UUID supplier,String unit,String minimum,String increment) {
        return offers.create(f.manager(),new SupplierOfferService.CreateOfferInput(supplier,f.productId(),unit,"SUP-"+unit,"Supplier-specific item",new BigDecimal(minimum),new BigDecimal(increment),null));
    }

    private void inRollback(java.util.function.Consumer<Fixture> work) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> { try { work.accept(fixture()); } finally { status.setRollbackOnly(); } });
    }

    private void expireQuotation(UUID quotationId) {
        Instant expiry=clock.instant().minusSeconds(1);
        setQuotationTimes(quotationId,expiry);
    }

    private void setQuotationTimes(UUID quotationId,Instant expiry) {
        jdbc.update("UPDATE supplier_quotations SET effective_from=?,expires_at=? WHERE id=?",
                Timestamp.from(expiry.minusSeconds(3600)),Timestamp.from(expiry),bytes(quotationId));
    }

    private Fixture fixture() {
        Jwt manager=principal("PROCUREMENT_MANAGER",true),reviewer=principal("SUPER_ADMIN",true),auditor=principal("AUDITOR",true),inventory=principal("INVENTORY_MANAGER",true),warehouseOnly=principal("PROCUREMENT_MANAGER",false);
        UUID category=UUID.randomUUID(),product=UUID.randomUUID(),conversion=UUID.randomUUID();
        String suffix=product.toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO categories(id,category_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",bytes(category),"OF-"+suffix,"Offer category");
        jdbc.update("INSERT INTO products(id,sku,product_name,category_id,base_unit_code,lifecycle_status,tax_treatment,gst_rate,hsn_code) VALUES(?,?,?,?,'PCS','ACTIVE','TAXABLE',18.0000,'1234')",bytes(product),"OFFER-"+suffix,"Offer product",bytes(category));
        jdbc.update("INSERT INTO product_unit_conversions(id,product_id,alternative_unit_code,conversion_factor,enabled,version,created_at,updated_at) VALUES(?,?,'BOX',12.000000,TRUE,0,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6))",bytes(conversion),bytes(product));
        var first=activeSupplier(manager,reviewer,"Offer supplier "+suffix);
        var second=activeSupplier(manager,reviewer,"Second offer supplier "+suffix);
        return new Fixture(manager,reviewer,auditor,inventory,warehouseOnly,first.id(),second.id(),product,category,conversion);
    }

    private SupplierCatalogueService.SupplierResponse activeSupplier(Jwt maker,Jwt reviewer,String name) {
        var draft=suppliers.create(maker,new SupplierCatalogueService.SupplierInput(name,null,"DISTRIBUTOR","UNREGISTERED",null,null,"IMMEDIATE",null,null,null,null));
        suppliers.addContact(maker,draft.id(),new SupplierCatalogueService.ContactInput("Primary",null,UUID.randomUUID()+"@offers.test",null,true));
        suppliers.addAddress(maker,draft.id(),new SupplierCatalogueService.AddressInput("REGISTERED","1 Offer Street",null,"Pune","Maharashtra","411001",true));
        var ready=suppliers.get(maker,draft.id());var submitted=suppliers.submit(maker,draft.id(),ready.version());
        return suppliers.decide(reviewer,draft.id(),submitted.version(),"APPROVED","Activate offer supplier");
    }

    private Jwt principal(String role,boolean global) {
        UUID id=UUID.randomUUID();String suffix=id.toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",bytes(id),"O-"+suffix,id+"@offers.test","Offer integration");
        if(role.equals("SUPER_ADMIN")) jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",bytes(UUID.randomUUID()),bytes(id));
        else {
            UUID warehouse=UUID.randomUUID(),assignment=UUID.randomUUID();
            jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)",bytes(warehouse),"OW-"+suffix,"Offer warehouse");
            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",bytes(assignment),bytes(id),bytes(warehouse));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,?,?,?)",bytes(UUID.randomUUID()),bytes(id),role,bytes(assignment),bytes(warehouse));
            if(global) jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,?,?)",bytes(UUID.randomUUID()),bytes(id),role,bytes(id));
        }
        UUID session=UUID.randomUUID();jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,CURRENT_TIMESTAMP(6))",bytes(session),bytes(id));
        return Jwt.withTokenValue("supplier-offer-test").header("alg","RS256").subject(id.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();
    }

    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    private record Fixture(Jwt manager,Jwt reviewer,Jwt auditor,Jwt inventory,Jwt warehouseOnly,UUID supplierId,UUID secondSupplierId,UUID productId,UUID categoryId,UUID conversionId) { }
}
