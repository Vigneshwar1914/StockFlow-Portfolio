package com.stockflow.reporting;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;

class ReportFileWriterTest {
    @Test
    void pdfWriterProducesReadablePdfAndEscapesUntrustedReportText() throws Exception {
        byte[] pdf = ReportFileWriter.pdf("Inventory", List.of("Product", "Quantity"),
                List.of(List.of("Widget (A)", "3")));

        assertThat(pdf).startsWith("%PDF-".getBytes(StandardCharsets.US_ASCII));
        try (var document = Loader.loadPDF(pdf)) {
            String text = new PDFTextStripper().getText(document);
            assertThat(text).contains("StockFlow", "Widget (A)", "Product", "Quantity", "Page 1");
        }
    }

    @Test
    void pdfHidesTechnicalIdentifiersWhilePreservingBusinessReferences() throws Exception {
        byte[] pdf = ReportFileWriter.pdf("Sales", List.of("id", "order_number", "customer", "warehouse_id"),
                List.of(List.of("123e4567-e89b-12d3-a456-426614174000", "SO-000014", "Northwind Stores",
                        "42661417-e89b-12d3-a456-123e4567abcd")));

        String text = new PDFTextStripper().getText(Loader.loadPDF(pdf));
        assertThat(text).contains("SO-000014", "Northwind Stores");
        assertThat(text).doesNotContain("123e4567-e89b-12d3-a456-426614174000", "42661417-e89b-12d3-a456-123e4567abcd", "Warehouse Id");
    }

    @Test
    void reportTimestampsUseConfiguredZoneWhileDateOnlyFieldsRemainDates() throws Exception {
        var metadata = new ReportFileWriter.Metadata("Sales",
                "Organization: StockFlow Electronics Distribution", 1,
                java.time.Instant.parse("2026-12-09T03:00:00Z"),
                java.time.ZoneId.of("Asia/Kolkata"));
        var rows = List.of(List.of("2026-12-09T03:00:00Z", "2026-12-09"));

        String pdf = new PDFTextStripper().getText(Loader.loadPDF(
                ReportFileWriter.pdf(metadata, List.of("created_at", "expected_delivery_date"), rows)));
        assertThat(pdf).contains("Generated 09 Dec 2026, 08:30 IST", "09 Dec 2026, 08:30 IST", "09 Dec 2026");

        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(
                ReportFileWriter.xlsx(metadata, List.of("created_at", "expected_delivery_date"), rows)))) {
            var sheet = workbook.getSheetAt(0);
            assertThat(sheet.getRow(2).getCell(0).getStringCellValue())
                    .isEqualTo("Generated 09 Dec 2026, 08:30 IST");
            assertThat(sheet.getRow(6).getCell(0).getStringCellValue())
                    .isEqualTo("Created At (Asia/Kolkata)");
            assertThat(sheet.getRow(7).getCell(0).getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(sheet.getRow(7).getCell(1).getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(sheet.getRow(7).getCell(0).getCellStyle().getDataFormatString()).contains("hh:mm");
            assertThat(sheet.getRow(7).getCell(1).getCellStyle().getDataFormatString()).doesNotContain("hh:mm");
            assertThat(org.apache.poi.ss.usermodel.DateUtil.getLocalDateTime(
                    sheet.getRow(7).getCell(0).getNumericCellValue()))
                    .isEqualTo(java.time.LocalDateTime.parse("2026-12-09T08:30:00"));
            assertThat(org.apache.poi.ss.usermodel.DateUtil.getLocalDateTime(
                    sheet.getRow(7).getCell(1).getNumericCellValue()).toLocalDate())
                    .isEqualTo(java.time.LocalDate.parse("2026-12-09"));
        }
    }

    @Test
    void dateOnlyExcelValuesAreStableAcrossJvmTimeZones() throws Exception {
        var original = java.util.TimeZone.getDefault();
        try {
            var values = new java.util.ArrayList<Double>();
            for (String jvmZone : List.of("UTC", "Asia/Kolkata")) {
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(jvmZone));
                byte[] workbookBytes = ReportFileWriter.xlsx(
                        new ReportFileWriter.Metadata("Purchases", "No additional filters", 1,
                                java.time.Instant.parse("2026-12-09T03:00:00Z"), java.time.ZoneId.of("Asia/Kolkata")),
                        List.of("expected_delivery_date"), List.of(List.of("2026-12-09")));
                try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(workbookBytes))) {
                    var cell = workbook.getSheetAt(0).getRow(7).getCell(0);
                    assertThat(cell.getCellType()).isEqualTo(CellType.NUMERIC);
                    assertThat(cell.getCellStyle().getDataFormatString()).doesNotContain("hh:mm");
                    values.add(cell.getNumericCellValue());
                }
            }
            assertThat(values).hasSize(2).containsOnly(values.get(0));
            assertThat(org.apache.poi.ss.usermodel.DateUtil.getLocalDateTime(values.get(0)).toLocalDate())
                    .isEqualTo(java.time.LocalDate.parse("2026-12-09"));
        } finally {
            java.util.TimeZone.setDefault(original);
        }
    }

    @Test
    void pdfWriterPaginatesAndRetainsLastBoundedRow() throws Exception {
        var rows = java.util.stream.IntStream.rangeClosed(1, 120)
                .mapToObj(index -> List.of("REPORT-ROW-" + index, Integer.toString(index))).toList();

        try (var document = Loader.loadPDF(ReportFileWriter.pdf("Inventory", List.of("Product", "Quantity"), rows))) {
            String text = new PDFTextStripper().getText(document);
            assertThat(document.getNumberOfPages()).isGreaterThan(1);
            assertThat(text).contains("REPORT-ROW-1", "REPORT-ROW-120", "Page 1");
        }
    }

    @Test
    void xlsxWriterProducesReadableWorkbookAndRetainsRows() throws Exception {
        var rows = java.util.stream.IntStream.rangeClosed(1, 120)
                .mapToObj(index -> List.of("REPORT-ROW-" + index, Integer.toString(index))).toList();
        byte[] xlsx = ReportFileWriter.xlsx("Inventory", List.of("Product", "Quantity"), rows);

        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(xlsx))) {
            var names = new java.util.HashSet<String>();
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) names.add(entry.getName());
            assertThat(names).contains("[Content_Types].xml", "xl/workbook.xml", "xl/worksheets/sheet1.xml");
        }
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            var sheet = workbook.getSheetAt(0);
            assertThat(sheet.getLastRowNum()).isEqualTo(126);
            assertThat(sheet.getRow(6).getCell(0).getStringCellValue()).isEqualTo("Product");
            assertThat(sheet.getRow(7).getCell(0).getStringCellValue()).isEqualTo("REPORT-ROW-1");
            assertThat(sheet.getRow(126).getCell(0).getStringCellValue()).isEqualTo("REPORT-ROW-120");
            assertThat(sheet.getRow(126).getCell(1).getCellStyle().getDataFormatString()).doesNotContain(".");
            assertThat(sheet.getRow(126).getCell(1).getCellType()).isEqualTo(CellType.NUMERIC);
        }
    }

    @Test
    void pdfWriterCreatesReadableMultiPageTableWithRepeatedHeadingsAndWrappedCells() throws Exception {
        var rows = java.util.stream.IntStream.rangeClosed(1, 120)
                .mapToObj(index -> List.of("123e4567-e89b-12d3-a456-426614174000", "SKU-" + index, "Long product description that must remain inside the page boundary", "PCS", "Hyderabad Distribution Centre", "3.500000", "0", "0", "3.500000"))
                .toList();
        byte[] pdfBytes = ReportFileWriter.pdf("Inventory Stock Report",
                List.of("product_id", "sku", "product_name", "unit_code", "warehouse", "sellable_quantity", "damaged_quantity", "quarantined_quantity", "physical_quantity"), rows);

        try (var document = Loader.loadPDF(pdfBytes)) {
            String text = new PDFTextStripper().getText(document);
            assertThat(document.getNumberOfPages()).isGreaterThan(1);
            assertThat(text).contains("StockFlow", "Inventory Stock Report", "Product Name", "Sellable", "SKU-120", "boundary");
            assertThat(text).doesNotContain("123e4567-e89b-12d3-a456-426614174000");
            var renderer = new org.apache.pdfbox.rendering.PDFRenderer(document);
            for (int page = 0; page < document.getNumberOfPages(); page++) {
                var image = renderer.renderImageWithDPI(page, 72);
                if (page == 0 || page == document.getNumberOfPages() - 1) {
                    var preview = java.nio.file.Path.of("target", "report-preview-" + (page + 1) + ".png");
                    javax.imageio.ImageIO.write(image, "PNG", preview.toFile());
                }
                int headerBottom = 0;
                for (int y = 0; y < image.getHeight(); y++) {
                    if ((image.getRGB(34, y) & 0xffffff) == 0x16423c) headerBottom = y;
                }
                assertThat(headerBottom).isPositive();
                int darkPixels = 0;
                for (int y = headerBottom + 1; y < headerBottom + 23; y++) {
                    for (int x = 36; x < image.getWidth() - 32; x++) {
                        if ((image.getRGB(x, y) & 255) < 120) darkPixels++;
                    }
                }
                assertThat(darkPixels).as("first row on page %s", page + 1).isGreaterThan(20);
            }
        }
    }

    @Test
    void xlsxWriterUsesReadableHeadingsNumericCellsAndBoundedTableLayout() throws Exception {
        byte[] xlsx = ReportFileWriter.xlsx("Inventory Stock Report",
                List.of("sku", "product_name", "sellable_quantity", "carrying_value"),
                List.of(List.of("001234567890123456", "=1+1", "1250.500000", "12345.60")));

        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            var sheet = workbook.getSheetAt(0);
            var header = sheet.getRow(6);
            assertThat(workbook.getStylesSource().getCTStylesheet().xmlText())
                    .contains("name=\"Normal\"");
            var row = sheet.getRow(7);
            assertThat(header.getCell(0).getStringCellValue()).isEqualTo("SKU");
            assertThat(header.getCell(2).getStringCellValue()).isEqualTo("Sellable Quantity");
            assertThat(row.getCell(0).getStringCellValue()).isEqualTo("001234567890123456");
            assertThat(row.getCell(1).getCellType()).isEqualTo(CellType.STRING);
            assertThat(row.getCell(1).getStringCellValue()).isEqualTo("=1+1");
            assertThat(row.getCell(2).getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(row.getCell(3).getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(row.getCell(3).getCellStyle().getDataFormatString()).contains("₹");
            assertThat(sheet.getPaneInformation().isFreezePane()).isTrue();
            assertThat(sheet.getColumnWidth(0)).isGreaterThan(8 * 256);
            try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(xlsx))) {
                String worksheet = null;
                for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                    if (entry.getName().equals("xl/worksheets/sheet1.xml")) worksheet = new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                }
                assertThat(worksheet).contains("<autoFilter ref=\"A7:D8\"");
            }
        }
    }

    @Test
    void allEightSupportedReportLayoutsCreateReadablePdfAndNumericWorkbookRows() throws Exception {
        var reports = new java.util.LinkedHashMap<String, List<String>>();
        reports.put("Inventory Stock", List.of("product_id", "sku", "product_name", "unit_code", "warehouse", "sellable_quantity", "damaged_quantity", "quarantined_quantity", "physical_quantity"));
        reports.put("Inventory Valuation", List.of("sku", "product_name", "unit_code", "warehouse", "physical_quantity", "valuation_status", "carrying_value"));
        reports.put("Low Stock", List.of("sku", "product_name", "unit_code", "warehouse", "sellable_quantity", "low_stock_threshold", "reorder_threshold"));
        reports.put("Stock Movements", List.of("id", "occurred_at", "sku", "product_name", "unit_code", "warehouse", "movement_type", "sellable_delta", "damaged_delta", "quarantined_delta", "reason", "carrying_value_delta"));
        reports.put("Purchases", List.of("id", "order_number", "supplier", "warehouse", "status", "expected_delivery_date", "order_total", "created_at"));
        reports.put("Sales", List.of("id", "order_number", "customer", "warehouse", "status", "order_total", "created_at"));
        reports.put("Warehouse Transfers", List.of("id", "transfer_number", "source_warehouse", "destination_warehouse", "status", "created_at"));
        reports.put("Stock Adjustments", List.of("id", "sku", "product_name", "warehouse", "status", "sellable_delta", "damaged_delta", "quarantined_delta", "unit_cost", "reason", "created_at"));

        for (var report : reports.entrySet()) {
            List<String> row = report.getValue().stream().map(ReportFileWriterTest::sampleValue).toList();
            var metadata = new ReportFileWriter.Metadata(report.getKey(), "Status: Pending · From: 2026-12-01", 1,
                    java.time.Instant.parse("2026-12-09T03:00:00Z"));
            byte[] pdf = ReportFileWriter.pdf(metadata, report.getValue(), List.of(row));
            try (var document = Loader.loadPDF(pdf)) {
                String text = new PDFTextStripper().getText(document);
                assertThat(text).contains("StockFlow", report.getKey(), "Matching records: 1", "Pending");
                long businessColumnCount = report.getValue().stream().filter(header -> !header.equals("id") && !header.endsWith("_id")).count();
                if (businessColumnCount > 6) {
                    assertThat(document.getPage(0).getMediaBox().getWidth()).isGreaterThan(document.getPage(0).getMediaBox().getHeight());
                } else {
                    assertThat(document.getPage(0).getMediaBox().getWidth()).isLessThan(document.getPage(0).getMediaBox().getHeight());
                }
            }
            byte[] xlsx = ReportFileWriter.xlsx(metadata, report.getValue(), List.of(row));
            try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
                var sheet = workbook.getSheetAt(0);
                var ordered = report.getValue().stream().filter(key -> !key.equals("id") && !key.endsWith("_id")).toList();
                assertThat(sheet.getRow(6).getPhysicalNumberOfCells()).isEqualTo(ordered.size());
                assertThat(sheet.getRow(7).getPhysicalNumberOfCells()).isEqualTo(ordered.size());
                StringBuilder workbookValues = new StringBuilder();
                for (Row valueRow : sheet) for (Cell valueCell : valueRow) workbookValues.append(valueCell.toString());
                assertThat(workbookValues.toString()).doesNotContain("123e4567-e89b-12d3-a456-426614174000");
                for (int column = 0; column < ordered.size(); column++) {
                    if (ordered.get(column).contains("quantity") || ordered.get(column).endsWith("_delta")
                            || ordered.get(column).contains("threshold") || ordered.get(column).contains("value")
                            || ordered.get(column).contains("total") || ordered.get(column).contains("cost")) {
                        assertThat(sheet.getRow(7).getCell(column).getCellType()).isEqualTo(CellType.NUMERIC);
                    }
                }
            }
        }
    }

    @Test
    void workbookRetainsExactDecimalPayloadBeyondExcelDisplayPrecision() throws Exception {
        String precise = "1234567890123.123456";
        byte[] data = ReportFileWriter.xlsx("Inventory Valuation", List.of("carrying_value"), List.of(List.of(precise)));
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(data))) {
            var cell = workbook.getSheetAt(0).getRow(7).getCell(0);
            assertThat(cell.getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(cell.getRawValue()).isEqualTo(precise);
        }
    }

    private static String sampleValue(String header) {
        if (header.equals("id") || header.endsWith("_id")) return "123e4567-e89b-12d3-a456-426614174000";
        if (header.equals("sku")) return "001234567890123456";
        if (header.equals("unit_code")) return "PCS";
        if (header.endsWith("_at")) return "2026-12-08T12:30:00Z";
        if (header.endsWith("_date")) return "2026-12-08";
        if (header.contains("quantity") || header.endsWith("_delta") || header.contains("threshold")
                || header.contains("value") || header.contains("total") || header.contains("cost")) return "1250.500000";
        if (header.equals("status")) return "PENDING_APPROVAL";
        if (header.equals("movement_type")) return "OPENING_STOCK";
        if (header.equals("reason")) return "Long business explanation that must wrap within the report table and remain readable.";
        return "StockFlow business record";
    }
}
