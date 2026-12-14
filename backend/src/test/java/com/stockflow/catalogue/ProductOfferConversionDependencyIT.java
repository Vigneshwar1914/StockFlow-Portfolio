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

import java.nio.ByteBuffer;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class ProductOfferConversionDependencyIT {
    @Autowired ProductCommercialService commercial;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    @Test void conversionRevisionDisablesDependentOfferAndInvalidatesPreferredSelectionAtomically() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            try {
                Jwt actor=inventoryManager();
                UUID category=UUID.randomUUID(),product=UUID.randomUUID(),conversion=UUID.randomUUID(),supplier=UUID.randomUUID(),offer=UUID.randomUUID();
                String suffix=product.toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
                jdbc.update("INSERT INTO categories(id,category_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",bytes(category),"PC-"+suffix,"Conversion category");
                jdbc.update("INSERT INTO products(id,sku,product_name,category_id,base_unit_code,lifecycle_status,tax_treatment,gst_rate,hsn_code) VALUES(?,?,?,?,'PCS','ACTIVE','TAXABLE',18.0000,'1234')",bytes(product),"PC-"+suffix,"Conversion product",bytes(category));
                jdbc.update("INSERT INTO product_unit_conversions(id,product_id,alternative_unit_code,conversion_factor,enabled,version,created_at,updated_at) VALUES(?,?,'BOX',12.000000,TRUE,0,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6))",bytes(conversion),bytes(product));
                jdbc.update("INSERT INTO suppliers(id,supplier_code,legal_name,gst_registration_status,payment_term_type,lifecycle_status) VALUES(?,?,?,'UNREGISTERED','IMMEDIATE','ACTIVE')",bytes(supplier),"SUP-"+Long.toUnsignedString(System.nanoTime()),"Conversion supplier");
                jdbc.update("INSERT INTO supplier_offers(id,supplier_id,product_id,purchase_unit_code,conversion_id,conversion_version,conversion_factor_snapshot,minimum_order_quantity,order_increment,lifecycle_status) VALUES(?,?,?,'BOX',?,0,12.000000,1.000000,1.000000,'ACTIVE')",bytes(offer),bytes(supplier),bytes(product),bytes(conversion));
                jdbc.update("INSERT INTO product_preferred_offers(product_id,offer_id,active,selection_version,selected_by,selected_at,reason) VALUES(?,?,TRUE,1,?,CURRENT_TIMESTAMP(6),'Test preferred offer')",bytes(product),bytes(offer),bytes(UUID.fromString(actor.getSubject())));

                var changed=commercial.updateConversion(actor,product,conversion,new ProductCommercialService.ConversionCommand("BOX","10.000000",true,0L,0L,"Supplier package changed"),false);

                assertThat(changed.version()).isEqualTo(1L);
                assertThat(jdbc.queryForObject("SELECT lifecycle_status FROM supplier_offers WHERE id=?",String.class,bytes(offer))).isEqualTo("INACTIVE");
                assertThat(jdbc.queryForObject("SELECT active FROM product_preferred_offers WHERE product_id=?",Boolean.class,bytes(product))).isFalse();
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_preferred_offer_history WHERE product_id=? AND action='INVALIDATED'",Integer.class,bytes(product))).isEqualTo(1);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='SUPPLIER_OFFER' AND resource_id=? AND action='CONVERSION_CHANGED'",Integer.class,bytes(offer))).isEqualTo(1);
            } finally { status.setRollbackOnly(); }
        });
    }

    @Test void unconfiguringProductTaxInvalidatesPreferredOfferAndLaterTaxSetupDoesNotRestoreIt() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            try {
                Jwt actor=superAdmin();
                UUID category=UUID.randomUUID(),product=UUID.randomUUID(),supplier=UUID.randomUUID(),offer=UUID.randomUUID();
                String suffix=product.toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
                jdbc.update("INSERT INTO categories(id,category_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",bytes(category),"PT-"+suffix,"Tax preference category");
                jdbc.update("INSERT INTO products(id,sku,product_name,category_id,base_unit_code,lifecycle_status,tax_treatment,gst_rate,hsn_code) VALUES(?,?,?,?,'PCS','ACTIVE','TAXABLE',18.0000,'1234')",bytes(product),"PT-"+suffix,"Tax preference product",bytes(category));
                jdbc.update("INSERT INTO suppliers(id,supplier_code,legal_name,gst_registration_status,payment_term_type,lifecycle_status) VALUES(?,?,?,'UNREGISTERED','IMMEDIATE','ACTIVE')",bytes(supplier),"SUP-"+Long.toUnsignedString(System.nanoTime()),"Tax preference supplier");
                jdbc.update("INSERT INTO supplier_offers(id,supplier_id,product_id,purchase_unit_code,conversion_factor_snapshot,minimum_order_quantity,order_increment,lifecycle_status) VALUES(?,?,?,'PCS',1.000000,1.000000,1.000000,'ACTIVE')",bytes(offer),bytes(supplier),bytes(product));
                UUID actorId=UUID.fromString(actor.getSubject());
                jdbc.update("INSERT INTO product_preferred_offers(product_id,offer_id,active,selection_version,selected_by,selected_at,reason) VALUES(?,?,TRUE,1,?,CURRENT_TIMESTAMP(6),'Test preferred offer')",bytes(product),bytes(offer),bytes(actorId));

                var unconfigured=commercial.setTax(actor,product,new ProductCommercialService.TaxCommand("UNCONFIGURED",null,null,0L,"Tax details temporarily unavailable"));
                assertThat(unconfigured.version()).isEqualTo(1L);
                assertThat(jdbc.queryForObject("SELECT active FROM product_preferred_offers WHERE product_id=?",Boolean.class,bytes(product))).isFalse();
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_preferred_offer_history WHERE product_id=? AND action='INVALIDATED'",Integer.class,bytes(product))).isEqualTo(1);

                commercial.setTax(actor,product,new ProductCommercialService.TaxCommand("TAXABLE","18.0000","1234",1L,"Tax details confirmed"));
                assertThat(jdbc.queryForObject("SELECT active FROM product_preferred_offers WHERE product_id=?",Boolean.class,bytes(product))).isFalse();
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='PRODUCT_PREFERRED_OFFER' AND resource_id=? AND action='INVALIDATED'",Integer.class,bytes(product))).isEqualTo(1);
            } finally { status.setRollbackOnly(); }
        });
    }

    private Jwt inventoryManager() {
        UUID id=UUID.randomUUID();String suffix=id.toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",bytes(id),"PC-"+suffix,id+"@conversion.test","Conversion reviewer");
        UUID warehouse=UUID.randomUUID(),assignment=UUID.randomUUID(),session=UUID.randomUUID();
        jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)",bytes(warehouse),"PCW-"+suffix,"Conversion warehouse");
        jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",bytes(assignment),bytes(id),bytes(warehouse));
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,'INVENTORY_MANAGER',?,?)",bytes(UUID.randomUUID()),bytes(id),bytes(assignment),bytes(warehouse));
        jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,'INVENTORY_MANAGER',?)",bytes(UUID.randomUUID()),bytes(id),bytes(id));
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,CURRENT_TIMESTAMP(6))",bytes(session),bytes(id));
        return Jwt.withTokenValue("conversion-dependency").header("alg","RS256").subject(id.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();
    }
    private Jwt superAdmin() {
        UUID id=UUID.randomUUID();String suffix=id.toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",bytes(id),"PTA-"+suffix,id+"@tax-preference.test","Tax reviewer");
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",bytes(UUID.randomUUID()),bytes(id));
        UUID session=UUID.randomUUID();jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,CURRENT_TIMESTAMP(6))",bytes(session),bytes(id));
        return Jwt.withTokenValue("tax-preference").header("alg","RS256").subject(id.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();
    }
    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
}
