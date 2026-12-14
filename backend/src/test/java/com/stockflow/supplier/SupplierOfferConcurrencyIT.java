package com.stockflow.supplier;

import com.stockflow.catalogue.ProductCommercialService;
import com.stockflow.employee.AuthorizationService;
import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class SupplierOfferConcurrencyIT {
    @Autowired SupplierOfferService offers;
    @Autowired SupplierCatalogueService suppliers;
    @Autowired ProductCommercialService commercial;
    @Autowired AuthorizationService authorization;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    @Test void concurrentQuotationReplacementAndPreferredSelectionHaveSingleWinners() throws Exception {
        Fixture f=fixture();
        try {
            var duplicateRace=race(
                    ()->createSame(f.first(),f.firstSupplier(),f.productId()),
                    ()->createSame(f.second(),f.firstSupplier(),f.productId()));
            assertThat(duplicateRace).containsExactlyInAnyOrder(true,false);
            UUID pieceOffer=uuid(jdbc.queryForObject("SELECT id FROM supplier_offers WHERE supplier_id=? AND product_id=? AND purchase_unit_code='PCS'",byte[].class,bytes(f.firstSupplier()),bytes(f.productId())));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM supplier_offers WHERE supplier_id=? AND product_id=? AND purchase_unit_code='PCS'",Integer.class,bytes(f.firstSupplier()),bytes(f.productId()))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='SUPPLIER_OFFER' AND resource_id=? AND action='OFFER_CREATED'",Integer.class,bytes(pieceOffer))).isEqualTo(1);

            var current=offers.get(f.first(),f.firstOffer());
            var quoteRace=race(
                    ()->replace(f.first(),f.firstOffer(),current.version(),"101.00"),
                    ()->replace(f.second(),f.firstOffer(),current.version(),"102.00"));
            assertThat(quoteRace).containsExactlyInAnyOrder(true,false);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM supplier_quotations WHERE offer_id=? AND quotation_status='CURRENT'",Integer.class,bytes(f.firstOffer()))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM supplier_quotations WHERE offer_id=?",Integer.class,bytes(f.firstOffer()))).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT current_quotation_id IS NOT NULL FROM supplier_offers WHERE id=?",Boolean.class,bytes(f.firstOffer()))).isTrue();

            var preferenceRace=race(
                    ()->prefer(f.first(),f.productId(),f.firstOffer()),
                    ()->prefer(f.second(),f.productId(),f.secondOffer()));
            assertThat(preferenceRace).containsExactlyInAnyOrder(true,false);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_preferred_offers WHERE product_id=?",Integer.class,bytes(f.productId()))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_preferred_offer_history WHERE product_id=?",Integer.class,bytes(f.productId()))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='PRODUCT_PREFERRED_OFFER' AND resource_id=? AND action='SELECTED'",Integer.class,bytes(f.productId()))).isEqualTo(1);
            assertThat(offers.preferred(f.first(),f.productId()).effective()).isTrue();
        } finally { cleanup(f); }
    }

    @Test void concurrentSupplierSuspensionAndOfferActivationLeaveNoEligibleOffer() throws Exception {
        Fixture f=fixture();
        try {
            var target=offers.create(f.first(),new SupplierOfferService.CreateOfferInput(f.firstSupplier(),f.productId(),"PCS",null,null,BigDecimal.ONE,BigDecimal.ONE,null));
            var supplier=suppliers.get(f.reviewer(),f.firstSupplier());
            var outcomes=race(
                    ()->activate(f.first(),target.id(),target.version()),
                    ()->suspend(f.reviewer(),supplier.id(),supplier.version()));
            assertThat(outcomes).contains(true);
            assertThat(suppliers.get(f.reviewer(),f.firstSupplier()).lifecycleStatus()).isEqualTo("SUSPENDED");
            assertThat(offers.get(f.first(),target.id()).lifecycleStatus()).isEqualTo("INACTIVE");
            assertThat(offers.evaluate(f.first(),target.id(),null).eligible()).isFalse();
        } finally { cleanup(f); }
    }

    @Test void conversionCommitBeforeQuotationCreationRejectsTheStaleOfferRevision() throws Exception {
        Fixture f=fixture();
        try {
            var original=offers.get(f.first(),f.firstOffer());
            var originalQuote=offers.currentQuotation(f.first(),f.firstOffer());
            prefer(f.first(),f.productId(),f.firstOffer());
            UUID conversion=conversionId(f.productId());
            var productLocked=new CountDownLatch(1); var quotationStarted=new CountDownLatch(1);
            try(var pool=Executors.newFixedThreadPool(2)) {
                var writer=pool.submit(()->new TransactionTemplate(transactions).executeWithoutResult(s->{
                    authorization.requireCapability(f.reviewer(),AuthorizationService.GlobalCapability.BARCODE_CONVERSION_MANAGE);
                    jdbc.queryForObject("SELECT id FROM products WHERE id=? FOR UPDATE",byte[].class,bytes(f.productId()));
                    productLocked.countDown(); await(quotationStarted);
                    changeConversion(f,conversion);
                }));
                var quotation=pool.submit(()->{
                    await(productLocked); quotationStarted.countDown();
                    try {
                        new TransactionTemplate(transactions).execute(s->offers.replaceQuotation(f.first(),f.firstOffer(),
                                new SupplierOfferService.QuotationInput("RACE-STALE",new BigDecimal("11.00"),"TAX_EXCLUSIVE",null,null,original.version(),"Concurrent conversion update")));
                        return true;
                    } catch(ResponseStatusException conflict) { if(conflict.getStatusCode()!=HttpStatus.CONFLICT)throw conflict;return false; }
                });
                writer.get(20,TimeUnit.SECONDS);
                assertThat(quotation.get(20,TimeUnit.SECONDS)).isFalse();
            }
            assertThat(offers.quotationHistory(f.first(),f.firstOffer())).hasSize(1);
            assertThat(offers.currentQuotation(f.first(),f.firstOffer()).conversionFactor()).isEqualTo(originalQuote.conversionFactor());
            assertThat(offers.evaluate(f.first(),f.firstOffer(),null).eligible()).isFalse();
            assertThat(offers.preferred(f.first(),f.productId()).effective()).isFalse();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='PRODUCT' AND action='CONVERSION_CHANGED' AND resource_id=?",Integer.class,bytes(f.productId()))).isEqualTo(1);
        } finally { cleanup(f); }
    }

    @Test void quotationCommitBeforeConversionPreservesItsSnapshotAndInvalidatesPreference() throws Exception {
        Fixture f=fixture();
        try {
            var original=offers.get(f.first(),f.firstOffer());
            prefer(f.first(),f.productId(),f.firstOffer());
            UUID conversion=conversionId(f.productId());
            var productLocked=new CountDownLatch(1); var conversionStarted=new CountDownLatch(1);
            try(var pool=Executors.newFixedThreadPool(2)) {
                var quotation=pool.submit(()->new TransactionTemplate(transactions).execute(s->{
                    authorization.requireCapability(f.first(),AuthorizationService.GlobalCapability.PURCHASE_COST_MANAGE);
                    jdbc.queryForObject("SELECT id FROM products WHERE id=? FOR UPDATE",byte[].class,bytes(f.productId()));
                    productLocked.countDown(); await(conversionStarted);
                    return offers.replaceQuotation(f.first(),f.firstOffer(),new SupplierOfferService.QuotationInput(
                            "RACE-COMMIT",new BigDecimal("12.00"),"TAX_EXCLUSIVE",null,null,original.version(),"Quotation wins conversion lock"));
                }));
                var writer=pool.submit(()->{
                    await(productLocked); conversionStarted.countDown();
                    new TransactionTemplate(transactions).executeWithoutResult(s->changeConversion(f,conversion));
                });
                var newQuote=quotation.get(20,TimeUnit.SECONDS); writer.get(20,TimeUnit.SECONDS);
                assertThat(newQuote.conversionVersion()).isEqualTo(0L);
                assertThat(newQuote.conversionFactor()).isEqualTo("12.000000");
            }
            assertThat(offers.quotationHistory(f.first(),f.firstOffer())).hasSize(2);
            assertThat(offers.currentQuotation(f.first(),f.firstOffer()).conversionFactor()).isEqualTo("12.000000");
            assertThat(offers.evaluate(f.first(),f.firstOffer(),null).eligible()).isFalse();
            assertThat(offers.preferred(f.first(),f.productId()).effective()).isFalse();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_preferred_offer_history WHERE product_id=? AND action='INVALIDATED'",Integer.class,bytes(f.productId()))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='SUPPLIER_OFFER' AND resource_id=? AND action='CONVERSION_CHANGED'",Integer.class,bytes(f.firstOffer()))).isEqualTo(1);
        } finally { cleanup(f); }
    }

    @Test void conversionCommitBeforeOfferActivationRejectsTheStaleOfferRevision() throws Exception {
        Fixture f=fixture();
        try {
            UUID conversion=conversionId(f.productId(),"CTN");
            var target=offers.create(f.first(),new SupplierOfferService.CreateOfferInput(f.firstSupplier(),f.productId(),"CTN",null,null,BigDecimal.ONE,BigDecimal.ONE,null));
            var productLocked=new CountDownLatch(1); var activationStarted=new CountDownLatch(1);
            try(var pool=Executors.newFixedThreadPool(2)) {
                var writer=pool.submit(()->new TransactionTemplate(transactions).executeWithoutResult(s->{
                    authorization.requireCapability(f.reviewer(),AuthorizationService.GlobalCapability.BARCODE_CONVERSION_MANAGE);
                    jdbc.queryForObject("SELECT id FROM products WHERE id=? FOR UPDATE",byte[].class,bytes(f.productId()));
                    productLocked.countDown(); await(activationStarted);
                    changeConversion(f,conversion,"CTN");
                }));
                var activation=pool.submit(()->{
                    await(productLocked); activationStarted.countDown();
                    try { new TransactionTemplate(transactions).execute(s->offers.activate(f.first(),target.id(),new SupplierOfferService.VersionedReason(target.version(),"Activate after conversion change"))); return true; }
                    catch(ResponseStatusException conflict) { if(conflict.getStatusCode()!=HttpStatus.CONFLICT)throw conflict; return false; }
                });
                writer.get(20,TimeUnit.SECONDS);
                assertThat(activation.get(20,TimeUnit.SECONDS)).isFalse();
            }
            assertThat(offers.get(f.first(),target.id()).lifecycleStatus()).isEqualTo("INACTIVE");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='SUPPLIER_OFFER' AND resource_id=? AND action='OFFER_ACTIVATED'",Integer.class,bytes(target.id()))).isZero();
            assertThat(offers.quotationHistory(f.first(),target.id())).isEmpty();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_configuration_history WHERE product_id=? AND configuration_type='CONVERSION' AND configuration_id=?",Integer.class,bytes(f.productId()),bytes(conversion))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='PRODUCT' AND resource_id=? AND action='CONVERSION_CHANGED'",Integer.class,bytes(f.productId()))).isEqualTo(1);
        } finally { cleanup(f); }
    }

    @Test void offerActivationCommitBeforeConversionDeactivatesOfferAndInvalidatesPreference() throws Exception {
        Fixture f=fixture();
        try {
            UUID conversion=conversionId(f.productId(),"CTN");
            var target=offers.create(f.first(),new SupplierOfferService.CreateOfferInput(f.firstSupplier(),f.productId(),"CTN",null,null,BigDecimal.ONE,BigDecimal.ONE,null));
            var productLocked=new CountDownLatch(1); var conversionStarted=new CountDownLatch(1);
            try(var pool=Executors.newFixedThreadPool(2)) {
                var activation=pool.submit(()->new TransactionTemplate(transactions).execute(s->{
                    authorization.requireCapability(f.first(),AuthorizationService.GlobalCapability.SUPPLIER_MANAGE);
                    jdbc.queryForObject("SELECT guard_id FROM category_hierarchy_guard WHERE guard_id=1 FOR UPDATE",Integer.class);
                    jdbc.queryForObject("SELECT id FROM products WHERE id=? FOR UPDATE",byte[].class,bytes(f.productId()));
                    productLocked.countDown(); await(conversionStarted);
                    var active=offers.activate(f.first(),target.id(),new SupplierOfferService.VersionedReason(target.version(),"Activate before conversion change"));
                    var quote=offers.replaceQuotation(f.first(),target.id(),new SupplierOfferService.QuotationInput("RACE-ACTIVATION",new BigDecimal("12.00"),"TAX_EXCLUSIVE",null,null,active.version(),"Prepare preferred offer"));
                    var preferred=offers.setPreferred(f.first(),f.productId(),new SupplierOfferService.PreferredInput(target.id(),0L,"Select before conversion change"));
                    assertThat(preferred.effective()).isTrue();
                    return active;
                }));
                var writer=pool.submit(()->{
                    await(productLocked); conversionStarted.countDown();
                    new TransactionTemplate(transactions).executeWithoutResult(s->changeConversion(f,conversion,"CTN"));
                });
                var active=activation.get(20,TimeUnit.SECONDS); writer.get(20,TimeUnit.SECONDS);
                assertThat(active.lifecycleStatus()).isEqualTo("ACTIVE");
            }
            var conversionRow=jdbc.queryForMap("SELECT version FROM product_unit_conversions WHERE id=?",bytes(conversion));
            new TransactionTemplate(transactions).executeWithoutResult(s->commercial.updateConversion(f.reviewer(),f.productId(),conversion,
                    new ProductCommercialService.ConversionCommand("CTN","15.000000",true,1L,((Number)conversionRow.get("version")).longValue(),"Invalidate activated offer"),false));
            assertThat(offers.get(f.first(),target.id()).lifecycleStatus()).isEqualTo("INACTIVE");
            assertThat(offers.quotationHistory(f.first(),target.id())).hasSize(1);
            assertThat(offers.currentQuotation(f.first(),target.id()).conversionFactor()).isEqualTo("24.000000");
            assertThat(offers.preferred(f.first(),f.productId()).effective()).isFalse();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_preferred_offer_history WHERE product_id=? AND action='INVALIDATED'",Integer.class,bytes(f.productId()))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='SUPPLIER_OFFER' AND resource_id=? AND action='CONVERSION_CHANGED'",Integer.class,bytes(target.id()))).isEqualTo(1);
        } finally { cleanup(f); }
    }

    private void changeConversion(Fixture f,UUID conversion) { changeConversion(f,conversion,"BOX"); }
    private void changeConversion(Fixture f,UUID conversion,String unit) {
        commercial.updateConversion(f.reviewer(),f.productId(),conversion,
                new ProductCommercialService.ConversionCommand(unit,"13.000000",true,0L,0L,"Conversion revision race"),false);
    }
    private UUID conversionId(UUID product) {
        return conversionId(product,"BOX");
    }
    private UUID conversionId(UUID product,String unit) { return uuid(jdbc.queryForObject("SELECT id FROM product_unit_conversions WHERE product_id=? AND alternative_unit_code=?",byte[].class,bytes(product),unit)); }
    private void await(CountDownLatch latch) {
        try { if(!latch.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("Concurrent conversion test synchronization timed out."); }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
    }

    private boolean createSame(Jwt actor,UUID supplier,UUID product) {
        try {
            new TransactionTemplate(transactions).execute(status -> offers.create(actor,new SupplierOfferService.CreateOfferInput(supplier,product,"PCS",null,null,BigDecimal.ONE,BigDecimal.ONE,null)));
            return true;
        } catch(ResponseStatusException conflict) { if(conflict.getStatusCode()!=HttpStatus.CONFLICT)throw conflict; return false; }
    }
    private boolean activate(Jwt actor,UUID offer,long version) {
        try { new TransactionTemplate(transactions).execute(status->offers.activate(actor,offer,new SupplierOfferService.VersionedReason(version,"Concurrent activation")));return true; }
        catch(ResponseStatusException conflict) { if(conflict.getStatusCode()!=HttpStatus.CONFLICT)throw conflict;return false; }
    }
    private boolean suspend(Jwt actor,UUID supplier,long version) {
        try { new TransactionTemplate(transactions).execute(status->suppliers.transition(actor,supplier,version,"suspend","Concurrent supplier hold"));return true; }
        catch(ResponseStatusException conflict) { if(conflict.getStatusCode()!=HttpStatus.CONFLICT)throw conflict;return false; }
    }

    private boolean replace(Jwt actor,UUID offer,long version,String price) {
        try {
            new TransactionTemplate(transactions).execute(status -> offers.replaceQuotation(actor,offer,
                    new SupplierOfferService.QuotationInput("RACE-"+price,new BigDecimal(price),"TAX_EXCLUSIVE",null,null,version,"Concurrent quotation revision")));
            return true;
        } catch(ResponseStatusException conflict) { if(conflict.getStatusCode()!=HttpStatus.CONFLICT)throw conflict; return false; }
    }
    private boolean prefer(Jwt actor,UUID product,UUID offer) {
        try {
            new TransactionTemplate(transactions).execute(status -> offers.setPreferred(actor,product,new SupplierOfferService.PreferredInput(offer,0L,"Concurrent explicit selection")));
            return true;
        } catch(ResponseStatusException conflict) { if(conflict.getStatusCode()!=HttpStatus.CONFLICT)throw conflict; return false; }
    }

    private java.util.List<Boolean> race(java.util.concurrent.Callable<Boolean> a,java.util.concurrent.Callable<Boolean> b) throws Exception {
        var barrier=new CyclicBarrier(3);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var first=pool.submit(()->awaitAndRun(barrier,a)); var second=pool.submit(()->awaitAndRun(barrier,b));
            barrier.await(10,TimeUnit.SECONDS);
            return java.util.List.of(first.get(20,TimeUnit.SECONDS),second.get(20,TimeUnit.SECONDS));
        }
    }
    private Boolean awaitAndRun(CyclicBarrier barrier,java.util.concurrent.Callable<Boolean> operation) {
        try { barrier.await(10,TimeUnit.SECONDS); return operation.call(); }
        catch(Exception failure) { throw new IllegalStateException("Concurrent supplier-offer command failed.",failure); }
    }

    private Fixture fixture() {
        Jwt first=principal(),second=principal(),reviewer=principal(true);
        return new TransactionTemplate(transactions).execute(status->{
            String suffix=UUID.randomUUID().toString().replace("-","").substring(0,10).toUpperCase(java.util.Locale.ROOT);
            UUID category=UUID.randomUUID(),product=UUID.randomUUID();
            jdbc.update("INSERT INTO categories(id,category_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",bytes(category),"SC-"+suffix,"Offer race category "+suffix);
            jdbc.update("INSERT INTO products(id,sku,product_name,category_id,base_unit_code,lifecycle_status,tax_treatment,gst_rate,hsn_code) VALUES(?,?,?,?,'PCS','ACTIVE','TAXABLE',18.0000,'1234')",bytes(product),"SC-"+suffix,"Offer race product",bytes(category));
            jdbc.update("INSERT INTO product_unit_conversions(id,product_id,alternative_unit_code,conversion_factor,enabled,version,created_at,updated_at) VALUES(?,?,'BOX',12.000000,TRUE,0,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6))",bytes(UUID.randomUUID()),bytes(product));
            jdbc.update("INSERT INTO product_unit_conversions(id,product_id,alternative_unit_code,conversion_factor,enabled,version,created_at,updated_at) VALUES(?,?,'CTN',24.000000,TRUE,0,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6))",bytes(UUID.randomUUID()),bytes(product));
            var supplierA=activeSupplier(first,reviewer,"Offer race supplier A "+suffix);
            var supplierB=activeSupplier(first,reviewer,"Offer race supplier B "+suffix);
            var a=makeOffer(first,supplierA.id(),product);var b=makeOffer(first,supplierB.id(),product);
            return new Fixture(first,second,reviewer,product,supplierA.id(),supplierB.id(),a.id(),b.id());
        });
    }
    private SupplierOfferService.OfferResponse makeOffer(Jwt actor,UUID supplier,UUID product) {
        var draft=offers.create(actor,new SupplierOfferService.CreateOfferInput(supplier,product,"BOX",null,null,BigDecimal.ONE,BigDecimal.ONE,null));
        var active=offers.activate(actor,draft.id(),new SupplierOfferService.VersionedReason(draft.version(),"Activate concurrent offer"));
        offers.replaceQuotation(actor,active.id(),new SupplierOfferService.QuotationInput(null,new BigDecimal("10.00"),"TAX_EXCLUSIVE",null,null,active.version(),"Initial quotation"));
        return offers.get(actor,draft.id());
    }
    private SupplierCatalogueService.SupplierResponse activeSupplier(Jwt maker,Jwt reviewer,String name) {
        var draft=suppliers.create(maker,new SupplierCatalogueService.SupplierInput(name,null,"OTHER","UNREGISTERED",null,null,"IMMEDIATE",null,null,null,null));
        suppliers.addContact(maker,draft.id(),new SupplierCatalogueService.ContactInput("Primary",null,UUID.randomUUID()+"@race.test",null,true));
        suppliers.addAddress(maker,draft.id(),new SupplierCatalogueService.AddressInput("REGISTERED","1 Offer Race Road",null,"Pune","Maharashtra","411001",true));
        var ready=suppliers.get(maker,draft.id());var submitted=suppliers.submit(maker,draft.id(),ready.version());
        return suppliers.decide(reviewer,draft.id(),submitted.version(),"APPROVED","Approve offer race supplier");
    }
    private Jwt principal() { return principal(false); }
    private Jwt principal(boolean admin) {
        UUID id=UUID.randomUUID();String suffix=id.toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",bytes(id),"S-"+suffix,id+"@offer-race.test","Offer race actor");
        if(admin) jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",bytes(UUID.randomUUID()),bytes(id));
        else {
            UUID warehouse=UUID.randomUUID(),assignment=UUID.randomUUID();
            jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)",bytes(warehouse),"SW-"+suffix,"Supplier offer race warehouse");
            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",bytes(assignment),bytes(id),bytes(warehouse));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,'PROCUREMENT_MANAGER',?,?)",bytes(UUID.randomUUID()),bytes(id),bytes(assignment),bytes(warehouse));
            jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,'PROCUREMENT_MANAGER',?)",bytes(UUID.randomUUID()),bytes(id),bytes(id));
        }
        UUID session=UUID.randomUUID();jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,CURRENT_TIMESTAMP(6))",bytes(session),bytes(id));
        return Jwt.withTokenValue("offer-race").header("alg","RS256").subject(id.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();
    }
    private void cleanup(Fixture f) {
        new TransactionTemplate(transactions).executeWithoutResult(status->{
            jdbc.update("UPDATE supplier_offers SET current_quotation_id=NULL WHERE product_id=?",bytes(f.productId()));
            jdbc.update("DELETE FROM business_audit_events WHERE (resource_type='SUPPLIER_OFFER' AND resource_id IN (SELECT id FROM supplier_offers WHERE product_id=?)) OR (resource_type='PRODUCT_PREFERRED_OFFER' AND resource_id=?)",bytes(f.productId()),bytes(f.productId()));
            jdbc.update("DELETE FROM product_preferred_offer_history WHERE product_id=?",bytes(f.productId()));
            jdbc.update("DELETE FROM product_preferred_offers WHERE product_id=?",bytes(f.productId()));
            jdbc.update("DELETE FROM supplier_quotations WHERE offer_id IN (SELECT id FROM supplier_offers WHERE product_id=?)",bytes(f.productId()));
            jdbc.update("DELETE FROM supplier_offers WHERE product_id=?",bytes(f.productId()));
            jdbc.update("DELETE FROM product_unit_conversions WHERE product_id=?",bytes(f.productId()));
            jdbc.update("DELETE FROM product_configuration_history WHERE product_id=?",bytes(f.productId()));
            jdbc.update("DELETE FROM business_audit_events WHERE resource_type='SUPPLIER' AND resource_id IN (?,?)",bytes(f.firstSupplier()),bytes(f.secondSupplier()));
            jdbc.update("DELETE FROM supplier_approval_history WHERE supplier_id IN (?,?)",bytes(f.firstSupplier()),bytes(f.secondSupplier()));
            jdbc.update("DELETE FROM supplier_contacts WHERE supplier_id IN (?,?)",bytes(f.firstSupplier()),bytes(f.secondSupplier()));
            jdbc.update("DELETE FROM supplier_addresses WHERE supplier_id IN (?,?)",bytes(f.firstSupplier()),bytes(f.secondSupplier()));
            jdbc.update("DELETE FROM suppliers WHERE id IN (?,?)",bytes(f.firstSupplier()),bytes(f.secondSupplier()));
            byte[] category=jdbc.queryForObject("SELECT category_id FROM products WHERE id=?",byte[].class,bytes(f.productId()));
            jdbc.update("DELETE FROM products WHERE id=?",bytes(f.productId()));
            jdbc.update("DELETE FROM categories WHERE id=?",category);
            UUID first=employeeId(f.first()),second=employeeId(f.second()),reviewer=employeeId(f.reviewer());
            jdbc.update("DELETE FROM employee_global_grants WHERE employee_id IN (?,?)",bytes(first),bytes(second));
            jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id IN (?,?,?)",bytes(first),bytes(second),bytes(reviewer));
            byte[] w1=jdbc.queryForObject("SELECT warehouse_id FROM employee_warehouse_assignments WHERE employee_id=?",byte[].class,bytes(first));
            byte[] w2=jdbc.queryForObject("SELECT warehouse_id FROM employee_warehouse_assignments WHERE employee_id=?",byte[].class,bytes(second));
            jdbc.update("DELETE FROM employee_warehouse_assignments WHERE employee_id IN (?,?)",bytes(first),bytes(second));
            jdbc.update("DELETE FROM authentication_sessions WHERE employee_id IN (?,?,?)",bytes(first),bytes(second),bytes(reviewer));
            jdbc.update("DELETE FROM warehouses WHERE id IN (?,?)",w1,w2);
            jdbc.update("DELETE FROM business_audit_events WHERE actor_employee_id IN (?,?,?)",bytes(first),bytes(second),bytes(reviewer));
            jdbc.update("DELETE FROM employees WHERE id IN (?,?,?)",bytes(first),bytes(second),bytes(reviewer));
        });
    }
    private static UUID employeeId(Jwt jwt) { return UUID.fromString(jwt.getSubject()); }
    private static UUID uuid(byte[] value) { ByteBuffer b=ByteBuffer.wrap(value);return new UUID(b.getLong(),b.getLong()); }
    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    private record Fixture(Jwt first,Jwt second,Jwt reviewer,UUID productId,UUID firstSupplier,UUID secondSupplier,UUID firstOffer,UUID secondOffer) { }
}
