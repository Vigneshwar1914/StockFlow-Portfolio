package com.stockflow.supplier;

import com.stockflow.inventory.ProductWarehouseMappingService;
import com.stockflow.platform.database.TestDatabaseGuard;
import com.stockflow.procurement.PurchaseOrderService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers=TestDatabaseGuard.class)
class PurchaseToReceiptIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired SupplierCatalogueService suppliers;
    @Autowired SupplierOfferService offers;
    @Autowired ProductWarehouseMappingService mappings;
    @Autowired PurchaseOrderService purchaseOrders;

    @Test @Transactional
    void approvedOrderSupportsPartialAndFullReceiptsAndPostsOnlyOwnedQuantities() {
        Fixture f=fixture();
        var order=createApprovedOrder(f);
        var line=order.lines().getFirst();
        var first=purchaseOrders.receive(f.stockManager(),new PurchaseOrderService.ReceiptCommand(order.id(),order.version(),UUID.randomUUID(),
                "First delivery",List.of(new PurchaseOrderService.ReceiptLineCommand(line.id(),new BigDecimal("5"),new BigDecimal("3"),BigDecimal.ONE,BigDecimal.ONE))));
        assertThat(first.lines()).singleElement().satisfies(x->{
            assertThat(x.deliveredQuantity()).isEqualByComparingTo("5");
            assertThat(x.acceptedQuantity()).isEqualByComparingTo("3");
            assertThat(x.damagedQuantity()).isEqualByComparingTo("1");
            assertThat(x.rejectedQuantity()).isEqualByComparingTo("1");
            assertThat(x.stockMovementId()).isNotNull();
        });
        assertThat(jdbc.queryForObject("SELECT fulfilled_quantity FROM purchase_order_lines WHERE id=?",BigDecimal.class,bytes(line.id())))
                .isEqualByComparingTo("4");
        assertThat(jdbc.queryForObject("SELECT sellable_quantity FROM inventory_balances WHERE mapping_id=?",BigDecimal.class,bytes(f.mappingId())))
                .isEqualByComparingTo("3");
        assertThat(jdbc.queryForObject("SELECT damaged_quantity FROM inventory_balances WHERE mapping_id=?",BigDecimal.class,bytes(f.mappingId())))
                .isEqualByComparingTo("1");
        assertThat(jdbc.queryForObject("SELECT carrying_value FROM inventory_balances WHERE mapping_id=?",BigDecimal.class,bytes(f.mappingId())))
                .isEqualByComparingTo("360");
        var partial=purchaseOrders.get(f.manager(),order.id());
        assertThat(partial.status()).isEqualTo("PARTIALLY_RECEIVED");
        assertThat(partial.lines().getFirst().outstandingQuantity()).isEqualByComparingTo("6");
        assertThatThrownBy(()->purchaseOrders.receive(f.stockManager(),new PurchaseOrderService.ReceiptCommand(order.id(),order.version(),UUID.randomUUID(),
                "Stale concurrent receipt",List.of(new PurchaseOrderService.ReceiptLineCommand(line.id(),BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ZERO,BigDecimal.ZERO)))))
                .isInstanceOf(ResponseStatusException.class);

        UUID idempotency=UUID.randomUUID();
        var secondCommand=new PurchaseOrderService.ReceiptCommand(order.id(),partial.version(),idempotency,"Final delivery",
                List.of(new PurchaseOrderService.ReceiptLineCommand(line.id(),new BigDecimal("6"),new BigDecimal("6"),BigDecimal.ZERO,BigDecimal.ZERO)));
        var second=purchaseOrders.receive(f.stockManager(),secondCommand);
        assertThat(purchaseOrders.receive(f.stockManager(),secondCommand).id()).isEqualTo(second.id());
        assertThat(purchaseOrders.get(f.manager(),order.id()).status()).isEqualTo("RECEIVED");
        assertThat(jdbc.queryForObject("SELECT sellable_quantity FROM inventory_balances WHERE mapping_id=?",BigDecimal.class,bytes(f.mappingId())))
                .isEqualByComparingTo("9");
        assertThat(jdbc.queryForObject("SELECT damaged_quantity FROM inventory_balances WHERE mapping_id=?",BigDecimal.class,bytes(f.mappingId())))
                .isEqualByComparingTo("1");
        assertThat(jdbc.queryForObject("SELECT carrying_value FROM inventory_balances WHERE mapping_id=?",BigDecimal.class,bytes(f.mappingId())))
                .isEqualByComparingTo("900");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_movements m JOIN inventory_source_documents src ON src.id=m.source_document_id JOIN goods_receipts r ON r.id=src.document_id WHERE m.movement_type='RECEIPT' AND src.document_type='GOODS_RECEIPT' AND r.purchase_order_id=?",Integer.class,bytes(order.id())))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='GOODS_RECEIPT' AND resource_id IN (SELECT id FROM goods_receipts WHERE purchase_order_id=?)",Integer.class,bytes(order.id())))
                .isEqualTo(2);
    }

    @Test @Transactional
    void requiresIndependentApprovalAndRejectsExcessOrUnauthorizedReceipt() {
        Fixture f=fixture();
        var draft=createDraftOrder(f);
        assertThatThrownBy(()->purchaseOrders.receive(f.stockManager(),new PurchaseOrderService.ReceiptCommand(draft.id(),draft.version(),UUID.randomUUID(),
                "Too early",List.of(new PurchaseOrderService.ReceiptLineCommand(draft.lines().getFirst().id(),BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ZERO,BigDecimal.ZERO)))))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(()->purchaseOrders.submit(f.stockManager(),draft.id(),new PurchaseOrderService.VersionedAction(draft.version(),"Unauthorized")))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        var submitted=purchaseOrders.submit(f.manager(),draft.id(),new PurchaseOrderService.VersionedAction(draft.version(),"Supplier confirmed quantity"));
        assertThatThrownBy(()->purchaseOrders.decide(f.manager(),draft.id(),new PurchaseOrderService.Decision("APPROVED",submitted.version(),"Self approval")))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        var approved=purchaseOrders.decide(f.admin(),draft.id(),new PurchaseOrderService.Decision("APPROVED",submitted.version(),"Independent approval"));
        var line=approved.lines().getFirst();
        assertThatThrownBy(()->purchaseOrders.receive(f.stockManager(),new PurchaseOrderService.ReceiptCommand(approved.id(),approved.version(),UUID.randomUUID(),
                "Over delivery",List.of(new PurchaseOrderService.ReceiptLineCommand(line.id(),new BigDecimal("11"),new BigDecimal("11"),BigDecimal.ZERO,BigDecimal.ZERO)))))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(()->purchaseOrders.create(f.stockManager(),new PurchaseOrderService.CreateCommand(f.supplier(),f.warehouse(),
                LocalDate.now().plusDays(2),UUID.randomUUID(),"Unauthorized order",List.of(new PurchaseOrderService.LineCommand(f.offer(),BigDecimal.TEN,BigDecimal.ZERO)))))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    private PurchaseOrderService.PurchaseOrderResponse createDraftOrder(Fixture f) {
        return purchaseOrders.create(f.manager(),new PurchaseOrderService.CreateCommand(f.supplier(),f.warehouse(),LocalDate.now().plusDays(10),
                UUID.randomUUID(),"Seasonal restock",List.of(new PurchaseOrderService.LineCommand(f.offer(),BigDecimal.TEN,new BigDecimal("10")))));
    }
    private PurchaseOrderService.PurchaseOrderResponse createApprovedOrder(Fixture f) {
        var draft=createDraftOrder(f);
        var submitted=purchaseOrders.submit(f.manager(),draft.id(),new PurchaseOrderService.VersionedAction(draft.version(),"Confirm supplier terms"));
        return purchaseOrders.decide(f.admin(),draft.id(),new PurchaseOrderService.Decision("APPROVED",submitted.version(),"Approved restock"));
    }

    private Fixture fixture() {
        Jwt manager=principal("PROCUREMENT_MANAGER",true,null),admin=principal("SUPER_ADMIN",false,null);
        UUID warehouse=UUID.randomUUID();
        UUID category=UUID.randomUUID(),product=UUID.randomUUID();String suffix=UUID.randomUUID().toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO warehouses(id,warehouse_code,name,warehouse_type,address_line_1,city,state,postal_code,lifecycle_status,ever_activated) VALUES(?,?,?,'BULK_STORAGE','1 Purchase Road','Pune','Maharashtra','411001','ACTIVE',TRUE)",bytes(warehouse),"PO-"+suffix,"Purchase warehouse "+suffix);
        Jwt stock=principal("INVENTORY_MANAGER",false,warehouse);
        jdbc.update("INSERT INTO categories(id,category_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",bytes(category),"PO-"+suffix,"Purchase category "+suffix);
        jdbc.update("INSERT INTO products(id,sku,product_name,category_id,base_unit_code,lifecycle_status,tax_treatment,gst_rate,hsn_code) VALUES(?,?,?,?,'KG','ACTIVE','TAXABLE',18.0000,'1234')",bytes(product),"PO-"+suffix,"Purchase product "+suffix,bytes(category));
        var mapping=mappings.create(stock,new ProductWarehouseMappingService.CreateMapping(product,warehouse,"Purchase workflow fixture"));
        var enabled=mappings.enable(stock,mapping.id(),new ProductWarehouseMappingService.VersionedReason(mapping.version(),"Enable purchase fixture"));
        var supplierDraft=suppliers.create(manager,new SupplierCatalogueService.SupplierInput("Purchase supplier "+suffix,null,"DISTRIBUTOR","UNREGISTERED",null,null,"IMMEDIATE",null,null,null,null));
        suppliers.addContact(manager,supplierDraft.id(),new SupplierCatalogueService.ContactInput("Primary",null,UUID.randomUUID()+"@purchase.test",null,true));
        suppliers.addAddress(manager,supplierDraft.id(),new SupplierCatalogueService.AddressInput("REGISTERED","1 Vendor Road",null,"Pune","Maharashtra","411001",true));
        var ready=suppliers.get(manager,supplierDraft.id());var pending=suppliers.submit(manager,supplierDraft.id(),ready.version());
        var supplier=suppliers.decide(admin,supplierDraft.id(),pending.version(),"APPROVED","Supplier onboarding approved");
        var offer=offers.create(manager,new SupplierOfferService.CreateOfferInput(supplier.id(),product,"KG","KG","Purchase item",BigDecimal.ONE,BigDecimal.ONE,null));
        var active=offers.activate(manager,offer.id(),new SupplierOfferService.VersionedReason(offer.version(),"Activate offer"));
        offers.replaceQuotation(manager,active.id(),new SupplierOfferService.QuotationInput("QUOTE-1",new BigDecimal("100"),"TAX_EXCLUSIVE",null,null,active.version(),"Current supplier quotation"));
        return new Fixture(manager,admin,stock,supplier.id(),warehouse,product,enabled.id(),active.id());
    }
    private Jwt principal(String role,boolean global,UUID warehouse) {
        UUID employee=UUID.randomUUID(),session=UUID.randomUUID();String suffix=employee.toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",bytes(employee),"PT-"+suffix,employee+"@purchase.test","Purchase workflow test");
        if(role.equals("SUPER_ADMIN")) jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",bytes(UUID.randomUUID()),bytes(employee));
        else {
            UUID assignment=UUID.randomUUID();
            if(warehouse==null){warehouse=UUID.randomUUID();jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)",bytes(warehouse),"PT-"+suffix,"Principal warehouse "+suffix);}
            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",bytes(assignment),bytes(employee),bytes(warehouse));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,?,?,?)",bytes(UUID.randomUUID()),bytes(employee),role,bytes(assignment),bytes(warehouse));
            if(global) jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,?,?)",bytes(UUID.randomUUID()),bytes(employee),role,bytes(employee));
        }
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,CURRENT_TIMESTAMP(6))",bytes(session),bytes(employee));
        return Jwt.withTokenValue("purchase-test").header("alg","RS256").subject(employee.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();
    }
    private static byte[] bytes(UUID id){return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();}
    private record Fixture(Jwt manager,Jwt admin,Jwt stockManager,UUID supplier,UUID warehouse,UUID product,UUID mappingId,UUID offer) { }
}
