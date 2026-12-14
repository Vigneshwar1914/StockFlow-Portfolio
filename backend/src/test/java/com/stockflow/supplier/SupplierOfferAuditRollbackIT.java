package com.stockflow.supplier;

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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class SupplierOfferAuditRollbackIT {
    @Autowired SupplierOfferService offers;
    @Autowired SupplierCatalogueService suppliers;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean BusinessAuditService audit;

    @Test void offerCreationRollsBackWhenMandatoryAuditFails() {
        Fixture f=fixture(false);
        try {
            doThrow(new DataAccessResourceFailureException("audit unavailable")).when(audit)
                    .recordSupplierOfferChange(any(),anyString(),any(),eq("OFFER_CREATED"),any(),any(),any());
            assertThatThrownBy(()->offers.create(f.manager(),new SupplierOfferService.CreateOfferInput(f.supplierId(),f.productId(),"PCS",null,null,BigDecimal.ONE,BigDecimal.ONE,null)))
                    .isInstanceOf(DataAccessResourceFailureException.class);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM supplier_offers WHERE supplier_id=? AND product_id=?",Integer.class,bytes(f.supplierId()),bytes(f.productId()))).isZero();
        } finally { cleanup(f); }
    }

    @Test void quotationReplacementRollsBackPointerAndHistoryWhenMandatoryAuditFails() {
        Fixture f=fixture(true);
        try {
            UUID quoteBefore=offers.get(f.manager(),f.offerId()).currentQuotationId();
            long version=offers.get(f.manager(),f.offerId()).version();
            doThrow(new DataAccessResourceFailureException("audit unavailable")).when(audit)
                    .recordSupplierOfferChange(any(),anyString(),eq(f.offerId()),eq("QUOTATION_REPLACED"),any(),any(),any());
            assertThatThrownBy(()->offers.replaceQuotation(f.manager(),f.offerId(),new SupplierOfferService.QuotationInput(null,new BigDecimal("12.50"),"TAX_EXCLUSIVE",null,null,version,"Replacement")))
                    .isInstanceOf(DataAccessResourceFailureException.class);
            assertThat(offers.get(f.manager(),f.offerId()).currentQuotationId()).isEqualTo(quoteBefore);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM supplier_quotations WHERE offer_id=?",Integer.class,bytes(f.offerId()))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT quotation_status FROM supplier_quotations WHERE id=?",String.class,bytes(quoteBefore))).isEqualTo("CURRENT");
        } finally { cleanup(f); }
    }

    private Fixture fixture(boolean withOffer) {
        Jwt manager=principal(false),reviewer=principal(true);
        return new TransactionTemplate(transactions).execute(status->{
            String suffix=UUID.randomUUID().toString().replace("-","").substring(0,10).toUpperCase(java.util.Locale.ROOT);
            UUID category=UUID.randomUUID(),product=UUID.randomUUID();
            jdbc.update("INSERT INTO categories(id,category_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",bytes(category),"AR-"+suffix,"Audit rollback category");
            jdbc.update("INSERT INTO products(id,sku,product_name,category_id,base_unit_code,lifecycle_status,tax_treatment,gst_rate,hsn_code) VALUES(?,?,?,?,'PCS','ACTIVE','TAXABLE',18.0000,'1234')",bytes(product),"AR-"+suffix,"Audit rollback product",bytes(category));
            var draft=suppliers.create(manager,new SupplierCatalogueService.SupplierInput("Audit rollback supplier "+suffix,null,"OTHER","UNREGISTERED",null,null,"IMMEDIATE",null,null,null,null));
            suppliers.addContact(manager,draft.id(),new SupplierCatalogueService.ContactInput("Primary",null,UUID.randomUUID()+"@audit.test",null,true));
            suppliers.addAddress(manager,draft.id(),new SupplierCatalogueService.AddressInput("REGISTERED","1 Audit Offer Road",null,"Pune","Maharashtra","411001",true));
            var ready=suppliers.get(manager,draft.id());var submitted=suppliers.submit(manager,draft.id(),ready.version());
            var supplier=suppliers.decide(reviewer,draft.id(),submitted.version(),"APPROVED","Approve audit fixture");
            UUID offerId=null;
            if(withOffer) {
                var offer=offers.create(manager,new SupplierOfferService.CreateOfferInput(supplier.id(),product,"PCS",null,null,BigDecimal.ONE,BigDecimal.ONE,null));
                var active=offers.activate(manager,offer.id(),new SupplierOfferService.VersionedReason(offer.version(),"Activate audit fixture"));
                offers.replaceQuotation(manager,active.id(),new SupplierOfferService.QuotationInput(null,new BigDecimal("10.00"),"TAX_EXCLUSIVE",null,null,active.version(),"Initial quotation"));
                offerId=active.id();
            }
            return new Fixture(manager,reviewer,supplier.id(),product,category,offerId);
        });
    }

    private Jwt principal(boolean admin) {
        UUID id=UUID.randomUUID();String suffix=id.toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",bytes(id),"RA-"+suffix,id+"@rollback-offer.test","Rollback offer actor");
        if(admin) jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",bytes(UUID.randomUUID()),bytes(id));
        else {
            UUID warehouse=UUID.randomUUID(),assignment=UUID.randomUUID();
            jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)",bytes(warehouse),"RAW-"+suffix,"Rollback offer warehouse");
            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",bytes(assignment),bytes(id),bytes(warehouse));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,'PROCUREMENT_MANAGER',?,?)",bytes(UUID.randomUUID()),bytes(id),bytes(assignment),bytes(warehouse));
            jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,'PROCUREMENT_MANAGER',?)",bytes(UUID.randomUUID()),bytes(id),bytes(id));
        }
        UUID session=UUID.randomUUID();jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,CURRENT_TIMESTAMP(6))",bytes(session),bytes(id));
        return Jwt.withTokenValue("offer-audit-rollback").header("alg","RS256").subject(id.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();
    }

    private void cleanup(Fixture f) {
        new TransactionTemplate(transactions).executeWithoutResult(status->{
            if(f.offerId()!=null) {
                jdbc.update("UPDATE supplier_offers SET current_quotation_id=NULL WHERE id=?",bytes(f.offerId()));
                jdbc.update("DELETE FROM supplier_quotations WHERE offer_id=?",bytes(f.offerId()));
                jdbc.update("DELETE FROM supplier_offers WHERE id=?",bytes(f.offerId()));
            }
            jdbc.update("DELETE FROM supplier_approval_history WHERE supplier_id=?",bytes(f.supplierId()));
            jdbc.update("DELETE FROM supplier_contacts WHERE supplier_id=?",bytes(f.supplierId()));
            jdbc.update("DELETE FROM supplier_addresses WHERE supplier_id=?",bytes(f.supplierId()));
            jdbc.update("DELETE FROM suppliers WHERE id=?",bytes(f.supplierId()));
            jdbc.update("DELETE FROM products WHERE id=?",bytes(f.productId()));
            jdbc.update("DELETE FROM categories WHERE id=?",bytes(f.categoryId()));
            UUID manager=UUID.fromString(f.manager().getSubject()),reviewer=UUID.fromString(f.reviewer().getSubject());
            jdbc.update("DELETE FROM employee_global_grants WHERE employee_id=?",bytes(manager));
            jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id IN (?,?)",bytes(manager),bytes(reviewer));
            byte[] warehouse=jdbc.queryForObject("SELECT warehouse_id FROM employee_warehouse_assignments WHERE employee_id=?",byte[].class,bytes(manager));
            jdbc.update("DELETE FROM employee_warehouse_assignments WHERE employee_id=?",bytes(manager));
            jdbc.update("DELETE FROM authentication_sessions WHERE employee_id IN (?,?)",bytes(manager),bytes(reviewer));
            jdbc.update("DELETE FROM warehouses WHERE id=?",warehouse);
            jdbc.update("DELETE FROM employees WHERE id IN (?,?)",bytes(manager),bytes(reviewer));
        });
    }
    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    private record Fixture(Jwt manager,Jwt reviewer,UUID supplierId,UUID productId,UUID categoryId,UUID offerId) { }
}
