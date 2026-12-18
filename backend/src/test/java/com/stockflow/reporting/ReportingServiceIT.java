package com.stockflow.reporting;

import com.stockflow.inventory.ProductWarehouseMappingService;
import com.stockflow.inventory.InventoryPostingAvailability;
import com.stockflow.inventory.InventoryPostingService;
import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;

import java.nio.ByteBuffer;
import java.math.BigDecimal;
import java.util.UUID;
import java.sql.Timestamp;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest @ActiveProfiles("test") @ContextConfiguration(initializers=TestDatabaseGuard.class)
class ReportingServiceIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired ReportingService reporting;
    @Autowired SettingsService settings;
    @Autowired ProductWarehouseMappingService mappings;
    @Autowired InventoryPostingService postings;
    @MockitoBean InventoryPostingAvailability postingAvailability;

    @Test @Transactional
    void dashboardAlertsAndInventoryReportUsePersistedWarehouseData() throws Exception {
        Fixture f=fixture();
        int configured = jdbc.update("UPDATE organization_settings SET time_zone='Asia/Kolkata' WHERE singleton_id=1");
        if (configured == 0) {
            jdbc.update("INSERT INTO organization_settings(singleton_id,organization_name,time_zone,updated_by,updated_at,version) VALUES(1,'Reporting test organization','Asia/Kolkata',?,CURRENT_TIMESTAMP(6),0)",
                    b(UUID.fromString(f.admin.getSubject())));
        }
        assertThat(reporting.dashboard(f.manager,f.warehouse).activeProducts()).isEqualTo(1);
        jdbc.update("UPDATE product_warehouse_mappings SET low_stock_threshold=12,reorder_threshold=20 WHERE id=?",b(f.mappingId));
        for(int quantity : new int[]{0, 11, 12, 13}) {
            jdbc.update("UPDATE inventory_balances SET sellable_quantity=? WHERE mapping_id=?",quantity,b(f.mappingId));
            long expected=quantity>0 && quantity<=12 ? 1 : 0;
            assertThat(reporting.dashboard(f.manager,f.warehouse).lowStockProducts()).isEqualTo(expected);
            assertThat(reporting.alerts(f.manager,f.warehouse,0,100).content().stream()
                    .filter(alert->alert.type().equals("LOW_STOCK")).count()).isEqualTo(expected);
        }
        jdbc.update("UPDATE inventory_balances SET sellable_quantity=0 WHERE mapping_id=?",b(f.mappingId));
        var dashboard=reporting.dashboard(f.admin,null);
        assertThat(dashboard.activeProducts()).isGreaterThanOrEqualTo(1);
        assertThat(dashboard.outOfStockProducts()).isGreaterThanOrEqualTo(1);
        assertThat(reporting.alerts(f.admin,null,0,100).content()).anySatisfy(a->assertThat(a.type()).isEqualTo("OUT_OF_STOCK"));
        var inventoryFilter=new ReportingService.Filter(f.warehouse,f.product,null,null,null);
        var report=reporting.report(f.admin,"inventory-stock",inventoryFilter,0,25);
        assertThat(report.totalElements()).isEqualTo(1);
        assertThat(report.report()).isEqualTo("Inventory Stock Report");
        assertThat(report.content().getFirst()).containsEntry("product_id",f.product.toString());
        var inventoryXlsx=reporting.export(f.admin,"inventory-stock",inventoryFilter,"xlsx");
        assertThat(inventoryXlsx.bytes()).startsWith((byte)0x50,(byte)0x4b);
        String warehouseCode=jdbc.queryForObject("SELECT warehouse_code FROM warehouses WHERE id=?",String.class,b(f.warehouse));
        String workbook=workbookText(inventoryXlsx.bytes());
        assertThat(workbook).contains("Reporting product", "Reporting warehouse", "Organization:", "Warehouse: "+warehouseCode+" · Reporting warehouse", "Product: RP-", "IST")
                .doesNotContain(f.warehouse.toString(),f.product.toString());
        try(var exported=WorkbookFactory.create(new java.io.ByteArrayInputStream(inventoryXlsx.bytes()))) {
            assertThat(exported.getNumberOfSheets()).isEqualTo(1);
            assertThat(exported.isSheetHidden(0)).isFalse();
            assertThat(exported.getSheetAt(0).getRow(6).getPhysicalNumberOfCells()).isEqualTo(8);
        }
        var inventoryPdf=reporting.export(f.admin,"inventory-stock",inventoryFilter,"pdf");
        assertThat(inventoryPdf.contentType()).isEqualTo("application/pdf");
        try(var document=Loader.loadPDF(inventoryPdf.bytes())) {
            assertThat(document.getDocumentInformation().getTitle()).isEqualTo("Inventory Stock Report");
            assertThat(new PDFTextStripper().getText(document)).contains("Reporting product", "Reporting warehouse", "Organization:", "Warehouse: "+warehouseCode, "IST")
                    .doesNotContain(f.warehouse.toString(),f.product.toString());
        }
        assertThat(reporting.dashboard(f.manager,f.warehouse).inventoryValuation()).isNull();
        assertThatThrownBy(()->reporting.report(f.manager,"inventory-valuation",new ReportingService.Filter(f.warehouse,null,null,null,null),0,25)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(()->reporting.export(f.manager,"inventory-valuation",new ReportingService.Filter(f.warehouse,null,null,null,null),"pdf")).isInstanceOf(AccessDeniedException.class);
        for(String name:java.util.List.of("inventory-valuation","low-stock","stock-movements","purchases","sales","warehouse-transfers","stock-adjustments")) {
            assertThat(reporting.report(f.admin,name,new ReportingService.Filter(f.warehouse,null,null,null,null),0,25)).isNotNull();
            for(String format:java.util.List.of("pdf","xlsx")) {
                var file=reporting.export(f.admin,name,new ReportingService.Filter(f.warehouse,null,null,null,null),format);
                assertThat(file.filename()).isEqualTo(name+"."+format);
                assertThat(file.bytes()).isNotEmpty();
                if(format.equals("pdf")) assertThat(pdfText(file.bytes())).contains("StockFlow");
                else assertThat(workbookSheet(file.bytes())).contains("<sheetData>");
            }
        }
    }

    @Test @Transactional
    void inventoryExportsIncludeAllOneHundredTwentyMatchingRows() {
        Fixture f=fixture();
        for(int i=1;i<120;i++) {
            UUID product=UUID.randomUUID();
            jdbc.update("INSERT INTO products(id,sku,product_name,category_id,base_unit_code,lifecycle_status) VALUES(?,?,?,?,'PCS','ACTIVE')",
                    b(product),"RX-"+UUID.randomUUID().toString().substring(0,12).toUpperCase(),"Export row "+i,b(f.category));
            var mapping=mappings.create(f.admin,new ProductWarehouseMappingService.CreateMapping(product,f.warehouse,"Report export fixture"));
            mappings.enable(f.admin,mapping.id(),new ProductWarehouseMappingService.VersionedReason(mapping.version(),"Enable report export fixture"));
        }
        var filter=new ReportingService.Filter(f.warehouse,null,null,null,null);

        var pdf=reporting.export(f.admin,"inventory-stock",filter,"pdf");
        var xlsx=reporting.export(f.admin,"inventory-stock",filter,"xlsx");

        assertThat(reporting.report(f.admin,"inventory-stock",filter,0,25).totalElements()).isEqualTo(120);
        assertThat(pdfText(pdf.bytes())).contains("Matching records: 120", "Export row 119", "Page 1");
        assertThat(pdfPageCount(pdf.bytes())).isGreaterThan(1);
        assertThat(workbookText(xlsx.bytes())).contains("Export row 119");
        assertThat(workbookDataRowCount(xlsx.bytes())).isEqualTo(120);
    }

    @Test @Transactional
    void stockMovementReportAndExportUseChronologicalOrderWithDeterministicIdTieBreak() throws Exception {
        Fixture f=fixture();
        when(postingAvailability.enabled(any())).thenReturn(true);
        var later=postings.post(f.admin,new InventoryPostingService.PostingCommand(f.mappingId,f.warehouse,UUID.randomUUID(),sourceDocument(f),
                InventoryPostingService.MovementType.RECEIPT,0L,BigDecimal.ONE,BigDecimal.ZERO,BigDecimal.ZERO,null,UUID.randomUUID(),null,"Later report fixture"));
        var earlier=postings.post(f.admin,new InventoryPostingService.PostingCommand(f.mappingId,f.warehouse,UUID.randomUUID(),sourceDocument(f),
                InventoryPostingService.MovementType.RECEIPT,1L,BigDecimal.ONE,BigDecimal.ZERO,BigDecimal.ZERO,null,UUID.randomUUID(),null,"Earlier report fixture"));
        jdbc.update("UPDATE stock_movements SET occurred_at=? WHERE id=?",Timestamp.from(Instant.parse("2026-12-02T00:00:00Z")),b(later.id()));
        jdbc.update("UPDATE stock_movements SET occurred_at=? WHERE id=?",Timestamp.from(Instant.parse("2026-12-01T00:00:00Z")),b(earlier.id()));

        var report=reporting.report(f.admin,"stock-movements",new ReportingService.Filter(f.warehouse,null,null,null,null),0,25);
        assertThat(report.content()).extracting(row->row.get("id")).containsExactly(earlier.id().toString(),later.id().toString());
        var export=reporting.export(f.admin,"stock-movements",new ReportingService.Filter(f.warehouse,null,null,null,null),"xlsx");
        try(var workbook=WorkbookFactory.create(new java.io.ByteArrayInputStream(export.bytes()))) {
            var sheet=workbook.getSheetAt(0);
            assertThat(sheet.getRow(7).getCell(sheet.getRow(6).getPhysicalNumberOfCells()-1).getStringCellValue()).isEqualTo(earlier.id().toString());
            assertThat(sheet.getRow(8).getCell(sheet.getRow(6).getPhysicalNumberOfCells()-1).getStringCellValue()).isEqualTo(later.id().toString());
        }
        Timestamp sameTime=Timestamp.from(Instant.parse("2026-12-03T00:00:00Z"));
        jdbc.update("UPDATE stock_movements SET occurred_at=? WHERE id IN (?,?)",sameTime,b(earlier.id()),b(later.id()));
        var tied=reporting.report(f.admin,"stock-movements",new ReportingService.Filter(f.warehouse,null,null,null,null),0,25);
        var idOrder=java.util.stream.Stream.of(earlier.id(),later.id()).map(UUID::toString).sorted().toList();
        assertThat(tied.content()).extracting(row->row.get("id")).containsExactlyElementsOf(idOrder);
    }

    @Test @Transactional(propagation=Propagation.NOT_SUPPORTED)
    void dashboardAndAlertsWorkWhenAuthorizationUsesTheirOwnTransactions() {
        UUID employee=UUID.randomUUID(),session=UUID.randomUUID(),emptyWarehouse=UUID.randomUUID();
        String suffix=UUID.randomUUID().toString().substring(0,8).toUpperCase();
        try {
            jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",
                    b(employee),"RP-"+suffix,employee+"@reporting.example","Reporting tester");
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",
                    b(UUID.randomUUID()),b(employee));
            jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,CURRENT_TIMESTAMP(6))",
                    b(session),b(employee));
            Jwt actor=Jwt.withTokenValue("reporting-http-style-test").header("alg","RS256")
                    .subject(employee.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();

            var dashboard=reporting.dashboard(actor,emptyWarehouse);
            assertThat(dashboard.activeProducts()).isZero();
            assertThat(dashboard.inventoryValuation()).isEqualByComparingTo(BigDecimal.ZERO);
            assertThat(dashboard.lowStockProducts()).isZero();
            assertThat(dashboard.outOfStockProducts()).isZero();
            assertThat(dashboard.pendingPurchaseOrders()).isZero();
            assertThat(dashboard.pendingSalesOrders()).isZero();
            assertThat(dashboard.pendingApprovals()).isZero();
            assertThat(dashboard.pendingTransfers()).isZero();
            assertThat(dashboard.monthlyPurchases()).hasSize(6).allSatisfy(total -> assertThat(total.total()).isEqualByComparingTo(BigDecimal.ZERO));
            assertThat(dashboard.monthlySales()).hasSize(6).allSatisfy(total -> assertThat(total.total()).isEqualByComparingTo(BigDecimal.ZERO));
            assertThat(dashboard.warehouseValuations()).isEmpty();
            assertThat(dashboard.recentActivity()).isEmpty();
            var alerts=reporting.alerts(actor,emptyWarehouse,0,5);
            assertThat(alerts.totalElements()).isZero();
            assertThat(alerts.content()).isEmpty();
        } finally {
            jdbc.update("DELETE FROM authentication_sessions WHERE id=?",b(session));
            jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id=?",b(employee));
            jdbc.update("DELETE FROM employees WHERE id=?",b(employee));
        }
    }

    @Test @Transactional
    void auditAndOrganizationSettingsRequireGlobalAdministrator() {
        Fixture f=fixture();
        assertThatThrownBy(()->reporting.audit(f.manager, null,null,null,null,null,0,25)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(()->settings.updateOrganization(f.manager,new SettingsService.OrganizationSettingsInput("Example","UTC",0,"Update")))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(settings.updateOrganization(f.admin,new SettingsService.OrganizationSettingsInput("StockFlow Demo","Asia/Kolkata",0,"Portfolio settings")))
                .satisfies(x->assertThat(x.version()).isEqualTo(1));
        assertThat(settings.updatePreferences(f.admin,new SettingsService.ProfilePreferencesInput("DARK","en-IN",0)).colorScheme()).isEqualTo("DARK");
        assertThat(reporting.audit(f.admin,"SETTINGS_UPDATED",null,null,null,null,0,25).totalElements()).isGreaterThanOrEqualTo(2);
    }

    private Fixture fixture(){
        UUID warehouse=UUID.randomUUID(),category=UUID.randomUUID(),product=UUID.randomUUID();String suffix=UUID.randomUUID().toString().substring(0,8).toUpperCase();
        jdbc.update("INSERT INTO warehouses(id,warehouse_code,name,warehouse_type,address_line_1,city,state,postal_code,lifecycle_status,ever_activated) VALUES(?,?,?,'BULK_STORAGE','1 Reporting Road','Pune','Maharashtra','411001','ACTIVE',TRUE)",b(warehouse),"RP-"+suffix,"Reporting warehouse "+suffix);
        jdbc.update("INSERT INTO categories(id,category_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",b(category),"RP-"+suffix,"Reporting category "+suffix);
        jdbc.update("INSERT INTO products(id,sku,product_name,category_id,base_unit_code,lifecycle_status) VALUES(?,?,?,?,'PCS','ACTIVE')",b(product),"RP-"+suffix,"Reporting product "+suffix,b(category));
        Jwt admin=principal("SUPER_ADMIN",null),manager=principal("INVENTORY_MANAGER",warehouse);
        var mapping=mappings.create(admin,new ProductWarehouseMappingService.CreateMapping(product,warehouse,"Reporting fixture"));
        mappings.enable(admin,mapping.id(),new ProductWarehouseMappingService.VersionedReason(mapping.version(),"Enable reporting fixture"));
        return new Fixture(warehouse,category,product,mapping.id(),admin,manager);
    }
    private UUID sourceDocument(Fixture f){
        UUID supplier=UUID.randomUUID(),order=UUID.randomUUID(),receipt=UUID.randomUUID(),source=UUID.randomUUID();String suffix=UUID.randomUUID().toString().substring(0,8).toUpperCase();
        UUID actor=UUID.fromString(f.admin.getSubject());
        jdbc.update("INSERT INTO suppliers(id,supplier_code,legal_name,supplier_type,gst_registration_status,lifecycle_status) VALUES(?,?,?,'DISTRIBUTOR','UNREGISTERED','ACTIVE')",b(supplier),"SUP-"+Long.toUnsignedString(UUID.randomUUID().getMostSignificantBits()),"Reporting source supplier");
        jdbc.update("INSERT INTO purchase_orders(id,order_number,idempotency_key,supplier_id,warehouse_id,status,expected_delivery_date,net_total,tax_total,order_total,created_by,reason,created_at) VALUES(?,?,?, ?,?,'DRAFT',CURRENT_DATE,0,0,0,?,'Reporting movement fixture',CURRENT_TIMESTAMP(6))",b(order),"PO-"+suffix,b(UUID.randomUUID()),b(supplier),b(f.warehouse),b(actor));
        jdbc.update("INSERT INTO goods_receipts(id,receipt_number,purchase_order_id,warehouse_id,idempotency_key,request_fingerprint,status,received_by,reason,correlation_id,received_at) VALUES(?,?,?,?,?,?,'POSTED',?,'Reporting movement fixture',?,CURRENT_TIMESTAMP(6))",b(receipt),"GRN-"+suffix,b(order),b(f.warehouse),b(UUID.randomUUID()),"0".repeat(64),b(actor),b(UUID.randomUUID()));
        jdbc.update("INSERT INTO inventory_source_documents(id,document_type,document_id) VALUES(?,'GOODS_RECEIPT',?)",b(source),b(receipt));
        return source;
    }
    private static String workbookSheet(byte[] bytes) {
        try(var zip=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(bytes))) {
            for(java.util.zip.ZipEntry entry;(entry=zip.getNextEntry())!=null;)
                if(entry.getName().equals("xl/worksheets/sheet1.xml"))return new String(zip.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            throw new AssertionError("Workbook worksheet is missing.");
        } catch(java.io.IOException failure) { throw new AssertionError("Workbook could not be inspected.",failure); }
    }
    private static String workbookText(byte[] bytes) {
        try (var workbook = WorkbookFactory.create(new java.io.ByteArrayInputStream(bytes))) {
            var sheet = workbook.getSheetAt(0);
            StringBuilder text = new StringBuilder();
            for (var row : sheet) for (var cell : row) text.append(cell.toString()).append(' ');
            return text.toString();
        } catch (java.io.IOException failure) { throw new AssertionError("Workbook could not be inspected.", failure); }
    }
    private static int workbookDataRowCount(byte[] bytes) {
        try (var workbook = WorkbookFactory.create(new java.io.ByteArrayInputStream(bytes))) {
            return workbook.getSheetAt(0).getLastRowNum() - 6;
        } catch (java.io.IOException failure) { throw new AssertionError("Workbook could not be inspected.", failure); }
    }
    private static String pdfText(byte[] bytes) {
        try (var document = Loader.loadPDF(bytes)) { return new PDFTextStripper().getText(document); }
        catch (java.io.IOException failure) { throw new AssertionError("PDF could not be inspected.", failure); }
    }
    private static int pdfPageCount(byte[] bytes) {
        try (var document = Loader.loadPDF(bytes)) { return document.getNumberOfPages(); }
        catch (java.io.IOException failure) { throw new AssertionError("PDF could not be inspected.", failure); }
    }
    private Jwt principal(String role,UUID warehouse){UUID employee=UUID.randomUUID(),session=UUID.randomUUID();String suffix=employee.toString().substring(0,8).toUpperCase();jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",b(employee),"RP-"+suffix,employee+"@reporting.example","Reporting tester");
        if(warehouse==null)jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",b(UUID.randomUUID()),b(employee));else{UUID assignment=UUID.randomUUID();jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",b(assignment),b(employee),b(warehouse));jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,'INVENTORY_MANAGER',?,?)",b(UUID.randomUUID()),b(employee),b(assignment),b(warehouse));}
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,CURRENT_TIMESTAMP(6))",b(session),b(employee));return Jwt.withTokenValue("reporting-test").header("alg","RS256").subject(employee.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();}
    private static byte[] b(UUID id){return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();}
    private record Fixture(UUID warehouse,UUID category,UUID product,UUID mappingId,Jwt admin,Jwt manager){}
}
