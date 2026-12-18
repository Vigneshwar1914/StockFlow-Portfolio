package com.stockflow.reporting;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.ooxml.POIXMLProperties;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormat;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Bounded, presentation-ready PDF and XLSX output for authorized report rows. */
final class ReportFileWriter {
    private static final float MARGIN = 32;
    private static final float BODY_FONT_SIZE = 7.5f;
    private static final DateTimeFormatter GENERATED_AT = DateTimeFormatter.ofPattern("dd MMM uuuu, HH:mm z", Locale.ENGLISH);
    private static final DateTimeFormatter DISPLAY_DATE = DateTimeFormatter.ofPattern("dd MMM uuuu", Locale.ENGLISH);
    private static final DateTimeFormatter DISPLAY_DATE_TIME = DateTimeFormatter.ofPattern("dd MMM uuuu, HH:mm z", Locale.ENGLISH);
    private static final Pattern DATE_ONLY = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    private ReportFileWriter() { }

    record Metadata(String reportTitle, String filters, long matchingRecords, Instant generatedAt, ZoneId timeZone) {
        Metadata(String reportTitle, String filters, long matchingRecords, Instant generatedAt) {
            this(reportTitle, filters, matchingRecords, generatedAt, ZoneOffset.UTC);
        }
    }

    static byte[] pdf(String title, List<String> headers, List<List<String>> rows) {
        return pdf(new Metadata(title, "No additional filters", rows.size(), Instant.now()), headers, rows);
    }

    static byte[] pdf(Metadata metadata, List<String> headers, List<List<String>> rows) {
        if (headers.isEmpty()) throw new IllegalArgumentException("A report needs at least one column.");
        List<String> sourceHeaders = headers;
        List<List<String>> sourceRows = rows;
        List<Integer> visibleColumns = java.util.stream.IntStream.range(0, sourceHeaders.size()).boxed()
                .filter(index -> !technicalIdentifier(metadata.reportTitle(), sourceHeaders.get(index))).toList();
        if (!visibleColumns.isEmpty() && visibleColumns.size() != headers.size()) {
            headers = visibleColumns.stream().map(sourceHeaders::get).toList();
            rows = sourceRows.stream().map(row -> visibleColumns.stream()
                    .map(index -> index < row.size() ? row.get(index) : "").toList()).toList();
        }
        boolean landscape = headers.size() > 6;
        PDRectangle pageSize = landscape
                ? new PDRectangle(PDRectangle.A4.getHeight(), PDRectangle.A4.getWidth())
                : PDRectangle.A4;
        PDType1Font regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        PDType1Font bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);

        List<PDPage> pages = new ArrayList<>();
        try (PDDocument document = new PDDocument()) {
            document.getDocumentInformation().setTitle(metadata.reportTitle());
            document.getDocumentInformation().setAuthor("StockFlow");
            document.getDocumentInformation().setSubject(metadata.filters());
            List<Float> widths = pdfColumnWidths(headers, rows, pageSize.getWidth() - MARGIN * 2, regular, metadata.timeZone());
            int rowIndex = 0;
            do {
                PDPage page = new PDPage(pageSize);
                document.addPage(page);
                pages.add(page);
                try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                    float y = pageSize.getHeight() - MARGIN;
                    y = drawReportHeading(stream, metadata, headers, y, pageSize.getWidth(), bold, regular);
                    y = drawTableHeader(stream, headers, widths, y, regular, bold, metadata.timeZone());
                    while (rowIndex < rows.size()) {
                        List<String> values = rows.get(rowIndex++);
                        List<List<String>> lines = wrapRow(values, headers, widths, regular, BODY_FONT_SIZE, metadata.timeZone());
                        float height = Math.max(22, lines.stream().mapToInt(List::size).max().orElse(1) * 9 + 8);
                        if (y - height < MARGIN + 20) {
                            rowIndex--;
                            break;
                        }
                        y = drawTableRow(stream, values, headers, lines, widths, y, height, rowIndex, regular, metadata.timeZone());
                    }
                }
            } while (rowIndex < rows.size());
            for (int index = 0; index < pages.size(); index++) {
                try (PDPageContentStream footer = new PDPageContentStream(document, pages.get(index),
                        PDPageContentStream.AppendMode.APPEND, true)) {
                    footer.setNonStrokingColor(new Color(33, 45, 42));
                    drawText(footer, regular, 8, pageSize.getWidth() - MARGIN - 45, MARGIN - 4,
                            "Page " + (index + 1));
                }
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            document.save(bytes);
            return bytes.toByteArray();
        } catch (Exception failure) {
            throw new IllegalStateException("Unable to create PDF report.", failure);
        }
    }

    static byte[] xlsx(String title, List<String> headers, List<List<String>> rows) {
        return xlsx(new Metadata(title, "No additional filters", rows.size(), Instant.now()), headers, rows);
    }

    static byte[] xlsx(Metadata metadata, List<String> headers, List<List<String>> rows) {
        if (headers.isEmpty()) throw new IllegalArgumentException("A report needs at least one column.");
        List<String> sourceHeaders = headers;
        List<List<String>> sourceRows = rows;
        List<Integer> visibleColumns = java.util.stream.IntStream.range(0, sourceHeaders.size()).boxed()
                .filter(index -> !technicalIdentifier(metadata.reportTitle(), sourceHeaders.get(index))).toList();
        if (!visibleColumns.isEmpty() && visibleColumns.size() != sourceHeaders.size()) {
            headers = visibleColumns.stream().map(sourceHeaders::get).toList();
            rows = sourceRows.stream().map(row -> visibleColumns.stream()
                    .map(index -> index < row.size() ? row.get(index) : "").toList()).toList();
        }
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            POIXMLProperties.CoreProperties properties = workbook.getProperties().getCoreProperties();
            properties.setTitle(metadata.reportTitle());
            properties.setCreator("StockFlow");
            var sheet = workbook.createSheet(sheetName(metadata.reportTitle()));
            sheet.setDisplayGridlines(false);

            Styles styles = styles(workbook);
            // POI's compact schema omits the typed named-style API.
            try (var cursor = workbook.getStylesSource().getCTStylesheet().newCursor()) {
                String namespace = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
                cursor.toEndToken();
                cursor.beginElement("cellStyles", namespace);
                cursor.insertAttributeWithValue("count", "1");
                cursor.beginElement("cellStyle", namespace);
                cursor.insertAttributeWithValue("name", "Normal");
                cursor.insertAttributeWithValue("xfId", "0");
                cursor.insertAttributeWithValue("builtinId", "0");
            }
            List<String> outputHeaders = headers;
            List<Integer> order = java.util.stream.IntStream.range(0, outputHeaders.size()).boxed()
                    .sorted(java.util.Comparator.comparing(index -> outputHeaders.get(index).equals("id") || outputHeaders.get(index).endsWith("_id")))
                    .toList();
            int columnCount = headers.size();
            Row brand = sheet.createRow(0);
            brand.setHeightInPoints(24);
            Cell brandCell = brand.createCell(0);
            brandCell.setCellValue("StockFlow");
            brandCell.setCellStyle(styles.brand());
            mergeAcross(sheet, 0, columnCount);

            Row title = sheet.createRow(1);
            title.setHeightInPoints(26);
            Cell titleCell = title.createCell(0);
            titleCell.setCellValue(metadata.reportTitle());
            titleCell.setCellStyle(styles.title());
            mergeAcross(sheet, 1, columnCount);

            Row generated = sheet.createRow(2);
            Cell generatedCell = generated.createCell(0);
            generatedCell.setCellValue("Generated " + GENERATED_AT.format(metadata.generatedAt().atZone(metadata.timeZone())));
            generatedCell.setCellStyle(styles.meta());
            mergeAcross(sheet, 2, columnCount);

            Row filters = sheet.createRow(3);
            Cell filterCell = filters.createCell(0);
            filterCell.setCellValue("Filters: " + safeText(metadata.filters()));
            filterCell.setCellStyle(styles.meta());
            mergeAcross(sheet, 3, columnCount);

            Row count = sheet.createRow(4);
            Cell countCell = count.createCell(0);
            countCell.setCellValue("Matching records: " + metadata.matchingRecords());
            countCell.setCellStyle(styles.meta());
            mergeAcross(sheet, 4, columnCount);

            int headerRowIndex = 6;
            Row header = sheet.createRow(headerRowIndex);
            header.setHeightInPoints(30);
            for (int column = 0; column < columnCount; column++) {
                Cell cell = header.createCell(column);
                cell.setCellValue(displayHeader(headers.get(order.get(column)), metadata.timeZone()));
                cell.setCellStyle(styles.header());
            }

            for (int index = 0; index < rows.size(); index++) {
                List<String> values = rows.get(index);
                Row row = sheet.createRow(headerRowIndex + 1 + index);
                row.setHeightInPoints(24);
                for (int column = 0; column < columnCount; column++) {
                    int source = order.get(column);
                    String key = headers.get(source);
                    String value = source < values.size() ? values.get(source) : "";
                    Cell cell = row.createCell(column);
                    writeCell(cell, key, value, styles, metadata.timeZone());
                }
            }

            sheet.createFreezePane(0, headerRowIndex + 1);
            int lastRow = headerRowIndex + rows.size();
            sheet.setAutoFilter(new org.apache.poi.ss.util.CellRangeAddress(headerRowIndex, lastRow, 0, columnCount - 1));
            for (int column = 0; column < columnCount; column++) {
                int source = order.get(column);
                int maxChars = displayHeader(headers.get(source), metadata.timeZone()).length() + 4;
                for (List<String> row : rows) {
                    if (source < row.size()) maxChars = Math.max(maxChars, row.get(source) == null ? 0 : row.get(source).length());
                }
                int width = Math.min(60 * 256, Math.max(12 * 256, (Math.min(maxChars, 56) + 2) * 256));
                sheet.setColumnWidth(column, width);
            }
            workbook.write(bytes);
            return bytes.toByteArray();
        } catch (Exception failure) {
            throw new IllegalStateException("Unable to create workbook.", failure);
        }
    }

    private static float drawReportHeading(PDPageContentStream stream, Metadata metadata, List<String> headers,
                                           float y, float pageWidth, PDType1Font bold, PDType1Font regular) throws Exception {
        float contentWidth = pageWidth - MARGIN * 2;
        stream.setNonStrokingColor(new Color(22, 66, 60));
        stream.addRect(MARGIN, y - 6, 4, 26);
        stream.fill();
        drawText(stream, bold, 12, MARGIN + 12, y + 5, "StockFlow");
        drawText(stream, regular, 8, MARGIN + 12, y - 7, "Inventory, procurement and order management");
        y -= 36;
        drawText(stream, bold, 16, MARGIN, y, safeText(metadata.reportTitle()));
        y -= 17;
        String generated = "Generated " + GENERATED_AT.format(metadata.generatedAt().atZone(metadata.timeZone()));
        drawText(stream, regular, 8, MARGIN, y, generated);
        y -= 13;
        drawWrappedText(stream, regular, 8, MARGIN, y, contentWidth,
                "Filters: " + safeText(metadata.filters()));
        y -= wrappedHeight("Filters: " + safeText(metadata.filters()), regular, 8, contentWidth) + 5;
        drawText(stream, bold, 8, MARGIN, y, "Matching records: " + metadata.matchingRecords());
        return y - 12;
    }

    private static float drawTableHeader(PDPageContentStream stream, List<String> headers, List<Float> widths,
                                         float y, PDType1Font regular, PDType1Font bold, ZoneId timeZone) throws Exception {
        float height = 24;
        float x = MARGIN;
        stream.setNonStrokingColor(new Color(22, 66, 60));
        stream.addRect(MARGIN, y - height, widths.stream().reduce(0f, Float::sum), height);
        stream.fill();
        for (int column = 0; column < headers.size(); column++) {
            String label = displayHeader(headers.get(column), timeZone);
            drawWrappedCell(stream, bold, 7, x + 4, y - 9, widths.get(column) - 8, label, Color.WHITE, 2);
            x += widths.get(column);
        }
        return y - height;
    }

    private static float drawTableRow(PDPageContentStream stream, List<String> values, List<String> headers,
                                      List<List<String>> lines, List<Float> widths, float y, float height,
                                      int rowNumber, PDType1Font font, ZoneId timeZone) throws Exception {
        float totalWidth = widths.stream().reduce(0f, Float::sum);
        if (rowNumber % 2 == 0) {
            stream.setNonStrokingColor(new Color(246, 247, 244));
            stream.addRect(MARGIN, y - height, totalWidth, height);
            stream.fill();
        }
        stream.setStrokingColor(new Color(224, 226, 222));
        stream.setLineWidth(0.35f);
        stream.moveTo(MARGIN, y - height);
        stream.lineTo(MARGIN + totalWidth, y - height);
        stream.stroke();
        stream.setNonStrokingColor(new Color(33, 45, 42));
        float x = MARGIN;
        for (int column = 0; column < widths.size(); column++) {
            float width = widths.get(column);
            String value = column < values.size() ? displayValue(headers.get(column), values.get(column), timeZone) : "";
            List<String> cellLines = lines.get(column);
            boolean right = numericHeader(headers.get(column)) && column < values.size() && isDecimal(values.get(column));
            for (int line = 0; line < cellLines.size(); line++) {
                String part = cellLines.get(line);
                float textWidth = font.getStringWidth(part) / 1000f * BODY_FONT_SIZE;
                float textX = right ? x + width - 4 - textWidth : x + 4;
                drawText(stream, font, BODY_FONT_SIZE, textX, y - 13 - line * 9, part);
            }
            x += width;
        }
        return y - height;
    }

    private static boolean technicalIdentifier(String reportTitle, String header) {
        if (header.equals("id") && reportTitle.equals("Stock Movement Report")) return false;
        return header.equals("id") || header.endsWith("_id");
    }

    private static List<Float> pdfColumnWidths(List<String> headers, List<List<String>> rows, float available, PDType1Font font, ZoneId timeZone) throws java.io.IOException {
        List<Float> weights = new ArrayList<>();
        float total = 0;
        for (int column = 0; column < headers.size(); column++) {
            int max = Math.min(displayHeader(headers.get(column), timeZone).length(), 32);
            for (List<String> row : rows) if (column < row.size() && row.get(column) != null)
                max = Math.max(max, Math.min(row.get(column).length(), 32));
            float weight = Math.max(8, max);
            weights.add(weight);
            total += weight;
        }
        List<Float> widths = new ArrayList<>();
        float remaining = available;
        for (int column = 0; column < weights.size(); column++) {
            float width = column == weights.size() - 1 ? remaining : available * weights.get(column) / total;
            width = Math.max(34, width);
            widths.add(width);
            remaining -= width;
        }
        if (remaining < 0) {
            float scale = available / widths.stream().reduce(0f, Float::sum);
            widths.replaceAll(width -> width * scale);
        }
        // Reserve the measured width of compact business references before distributing flexible space.
        for (int column = 0; column < headers.size(); column++) {
            String key = headers.get(column);
            if (!referenceColumn(key)) continue;
            float required = widths.get(column);
            for (var row : rows) {
                if (column < row.size() && row.get(column) != null && row.get(column).length() <= 32)
                    required = Math.max(required, 9 + font.getStringWidth(safeText(row.get(column))) * BODY_FONT_SIZE / 1000);
            }
            float spare = 0;
            for (int i = 0; i < widths.size(); i++)
                if (!referenceColumn(headers.get(i))) spare += Math.max(0, widths.get(i) - 34);
            float extra = Math.min(spare, required - widths.get(column));
            if (extra <= 0) continue;
            for (int i = 0; i < widths.size(); i++)
                if (!referenceColumn(headers.get(i))) widths.set(i, widths.get(i) - extra * Math.max(0, widths.get(i) - 34) / spare);
            widths.set(column, widths.get(column) + extra);
        }
        return widths;
    }

    private static boolean referenceColumn(String key) {
        return key.equals("sku") || key.endsWith("_number");
    }

    private static List<List<String>> wrapRow(List<String> values, List<String> headers, List<Float> widths,
                                               PDType1Font font, float fontSize, ZoneId timeZone) throws Exception {
        List<List<String>> result = new ArrayList<>();
        for (int column = 0; column < widths.size(); column++) {
            String value = column < values.size() ? displayValue(headers.get(column), values.get(column), timeZone) : "";
            result.add(wrap(value, font, fontSize, Math.max(12, widths.get(column) - 8)));
        }
        return result;
    }

    private static List<String> wrap(String text, PDType1Font font, float fontSize, float width) throws Exception {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : pdfSafe(text).split("\\s+")) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (fits(candidate, font, fontSize, width)) {
                if (!line.isEmpty()) line.append(' ');
                line.append(word);
                continue;
            }
            if (!line.isEmpty()) {
                lines.add(line.toString());
                line.setLength(0);
            }
            if (fits(word, font, fontSize, width)) line.append(word);
            else {
                for (int index = 0; index < word.length();) {
                    int end = index + 1;
                    while (end <= word.length() && fits(word.substring(index, end), font, fontSize, width)) end++;
                    int split = Math.max(index + 1, end - 1);
                    lines.add(word.substring(index, split));
                    index = split;
                }
            }
        }
        if (!line.isEmpty()) lines.add(line.toString());
        return lines.isEmpty() ? List.of("") : lines;
    }

    private static boolean fits(String text, PDType1Font font, float fontSize, float width) throws Exception {
        return font.getStringWidth(text) / 1000f * fontSize <= width;
    }

    private static void drawWrappedCell(PDPageContentStream stream, PDType1Font font, float fontSize,
                                        float x, float y, float width, String value, Color color, int maxLines) throws Exception {
        stream.setNonStrokingColor(color);
        List<String> lines = wrap(value, font, fontSize, width);
        for (int index = 0; index < Math.min(lines.size(), maxLines); index++)
            drawText(stream, font, fontSize, x, y - index * 8, lines.get(index));
    }

    private static float wrappedHeight(String value, PDType1Font font, float size, float width) throws Exception {
        return wrap(value, font, size, width).size() * 9f;
    }

    private static void drawWrappedText(PDPageContentStream stream, PDType1Font font, float size,
                                        float x, float y, float width, String value) throws Exception {
        stream.setNonStrokingColor(new Color(70, 74, 72));
        List<String> lines = wrap(value, font, size, width);
        for (int index = 0; index < lines.size(); index++) drawText(stream, font, size, x, y - index * 9, lines.get(index));
    }

    private static void drawText(PDPageContentStream stream, PDType1Font font, float size,
                                 float x, float y, String value) throws Exception {
        stream.beginText();
        stream.setFont(font, size);
        stream.newLineAtOffset(x, y);
        stream.showText(pdfSafe(value));
        stream.endText();
    }

    private static Styles styles(XSSFWorkbook workbook) {
        Font brandFont = workbook.createFont();
        brandFont.setBold(true);
        brandFont.setFontHeightInPoints((short) 15);
        brandFont.setColor(IndexedColors.DARK_GREEN.getIndex());
        Font titleFont = workbook.createFont();
        titleFont.setBold(true);
        titleFont.setFontHeightInPoints((short) 14);
        Font headerFont = workbook.createFont();
        headerFont.setBold(true);
        headerFont.setColor(IndexedColors.WHITE.getIndex());
        CellStyle brand = workbook.createCellStyle();
        brand.setFont(brandFont);
        CellStyle title = workbook.createCellStyle();
        title.setFont(titleFont);
        CellStyle meta = workbook.createCellStyle();
        meta.setWrapText(true);
        var header = workbook.createCellStyle();
        header.setFont(headerFont);
        header.setFillForegroundColor(new XSSFColor(new Color(22, 66, 60), null));
        header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        header.setAlignment(HorizontalAlignment.LEFT);
        header.setVerticalAlignment(VerticalAlignment.CENTER);
        header.setWrapText(true);
        CellStyle text = workbook.createCellStyle();
        text.setVerticalAlignment(VerticalAlignment.CENTER);
        text.setWrapText(true);
        CellStyle number = workbook.createCellStyle();
        number.setAlignment(HorizontalAlignment.RIGHT);
        number.setVerticalAlignment(VerticalAlignment.CENTER);
        DataFormat dataFormat = workbook.createDataFormat();
        number.setDataFormat(dataFormat.getFormat("#,##,##0.######;[Red](#,##,##0.######)"));
        CellStyle integer = workbook.createCellStyle();
        integer.cloneStyleFrom(number);
        integer.setDataFormat(dataFormat.getFormat("#,##,##0;[Red](#,##,##0)"));
        CellStyle currency = workbook.createCellStyle();
        currency.setAlignment(HorizontalAlignment.RIGHT);
        currency.setVerticalAlignment(VerticalAlignment.CENTER);
        currency.setDataFormat(dataFormat.getFormat("[$₹-en-IN] #,##,##0.00;[Red]([$₹-en-IN] #,##,##0.00)"));
        CellStyle dateOnly = workbook.createCellStyle();
        dateOnly.setDataFormat(dataFormat.getFormat("dd-mmm-yyyy"));
        dateOnly.setAlignment(HorizontalAlignment.RIGHT);
        dateOnly.setVerticalAlignment(VerticalAlignment.CENTER);
        CellStyle dateTime = workbook.createCellStyle();
        dateTime.setDataFormat(dataFormat.getFormat("dd-mmm-yyyy hh:mm"));
        dateTime.setAlignment(HorizontalAlignment.RIGHT);
        dateTime.setVerticalAlignment(VerticalAlignment.CENTER);
        return new Styles(brand, title, meta, header, text, number, integer, currency, dateOnly, dateTime);
    }

    private static void writeCell(Cell cell, String header, String raw, Styles styles, ZoneId timeZone) {
        String value = raw == null ? "" : raw.strip();
        if (value.isEmpty()) {
            cell.setCellValue("");
            cell.setCellStyle(styles.text());
        } else if (dateHeader(header) && tryDate(cell, header, value, styles, timeZone)) {
            return;
        } else if (numericHeader(header) && tryNumber(cell, header, value, styles)) {
            return;
        } else {
            cell.setCellValue(displayValue(header, raw, timeZone));
            cell.setCellStyle(styles.text());
        }
    }

    private static boolean tryDate(Cell cell, String header, String value, Styles styles, ZoneId timeZone) {
        try {
            if (DATE_ONLY.matcher(value).matches()) {
                LocalDate date = LocalDate.parse(value);
                cell.setCellValue(org.apache.poi.ss.usermodel.DateUtil.getExcelDate(date.atStartOfDay()));
                cell.setCellStyle(styles.dateOnly());
                return true;
            }
            LocalDateTime local = value.contains("T")
                    ? (value.endsWith("Z") || value.matches(".*[+-]\\d{2}:?\\d{2}$")
                        ? OffsetDateTime.parse(value).atZoneSameInstant(timeZone).toLocalDateTime()
                        : LocalDateTime.parse(value))
                    : LocalDate.parse(value).atStartOfDay();
            cell.setCellValue(org.apache.poi.ss.usermodel.DateUtil.getExcelDate(local));
            cell.setCellStyle(styles.dateTime());
            return true;
        } catch (RuntimeException invalidDate) {
            return false;
        }
    }

    private static boolean tryNumber(Cell cell, String header, String value, Styles styles) {
        try {
            BigDecimal decimal = new BigDecimal(value);
            // Write the decimal directly to the numeric OOXML cell, without a binary64 round trip.
            ((XSSFCell) cell).getCTCell().setV(decimal.toPlainString());
            cell.setCellStyle(currencyHeader(header) ? styles.currency() : decimal.stripTrailingZeros().scale() <= 0 ? styles.integer() : styles.number());
            return true;
        } catch (NumberFormatException invalidNumber) {
            return false;
        }
    }

    private static boolean currencyHeader(String header) {
        String key = header.toLowerCase(Locale.ROOT);
        return key.contains("value") || key.contains("total") || key.contains("cost")
                || key.contains("price") || key.contains("amount");
    }

    private static String displayHeader(String key, ZoneId timeZone) {
        String label = switch (key.toLowerCase(Locale.ROOT)) {
            case "sku" -> "SKU";
            case "id" -> "Record ID";
            case "product_id" -> "Product ID";
            case "unit_code" -> "Unit";
            case "occurred_at" -> "Occurred At";
            case "created_at" -> "Created At";
            case "dispatched_at" -> "Dispatched At";
            case "received_at" -> "Received At";
            case "order_total" -> "Order Total (INR)";
            case "carrying_value", "carrying_value_delta" -> "Inventory Value (INR)";
            case "unit_cost" -> "Unit Cost (INR)";
            default -> titleCase(key.replace('_', ' '));
        };
        return key.toLowerCase(Locale.ROOT).endsWith("_at") ? label + " (" + timeZone + ")" : label;
    }

    private static String displayValue(String header, String raw, ZoneId timeZone) {
        if (raw == null || raw.isBlank()) return "";
        String value = safeText(raw.strip());
        String key = header.toLowerCase(Locale.ROOT);
        if (numericHeader(key)) {
            try {
                BigDecimal decimal = new BigDecimal(value).stripTrailingZeros();
                String formatted = currencyHeader(key) ? decimal.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() : decimal.toPlainString();
                boolean negative = formatted.startsWith("-");
                String unsigned = negative ? formatted.substring(1) : formatted;
                String[] parts = unsigned.split("\\.", -1);
                String result = (negative ? "-" : "") + indianGrouping(parts[0])
                        + (parts.length == 2 ? "." + parts[1] : "");
                return currencyHeader(key) ? "INR " + result : result;
            } catch (NumberFormatException ignored) { }
        }
        if (dateHeader(key)) {
            try {
                if (DATE_ONLY.matcher(value).matches()) return DISPLAY_DATE.format(LocalDate.parse(value));
                try { return DISPLAY_DATE_TIME.format(OffsetDateTime.parse(value).toInstant().atZone(timeZone)); }
                catch (RuntimeException noOffset) {
                    return DISPLAY_DATE_TIME.format(ZonedDateTime.of(LocalDateTime.parse(value), timeZone));
                }
            } catch (RuntimeException ignored) { }
        }
        if (key.equals("status") || key.endsWith("_status") || key.equals("movement_type"))
            return titleCase(value.toLowerCase(Locale.ROOT).replace('_', ' '));
        return value;
    }

    private static String indianGrouping(String integer) {
        if (integer.length() <= 3) return integer;
        String prefix = integer.substring(0, integer.length() - 3);
        StringBuilder grouped = new StringBuilder(integer.substring(integer.length() - 3));
        for (int end = prefix.length(); end > 0; end -= 2) {
            int start = Math.max(0, end - 2);
            grouped.insert(0, prefix.substring(start, end) + ",");
        }
        return grouped.toString();
    }

    private static String titleCase(String value) {
        StringBuilder result = new StringBuilder();
        for (String word : value.split("\\s+")) {
            if (!result.isEmpty()) result.append(' ');
            if (word.equalsIgnoreCase("id")) result.append("ID");
            else if (word.equalsIgnoreCase("sku")) result.append("SKU");
            else result.append(word.isEmpty() ? "" : word.substring(0, 1).toUpperCase(Locale.ROOT) + word.substring(1));
        }
        return result.toString();
    }

    private static boolean numericHeader(String header) {
        String key = header.toLowerCase(Locale.ROOT);
        return key.contains("quantity") || key.endsWith("_delta") || key.contains("threshold")
                || key.contains("value") || key.contains("total") || key.contains("cost")
                || key.contains("price") || key.equals("count");
    }

    private static boolean dateHeader(String header) {
        String key = header.toLowerCase(Locale.ROOT);
        return key.endsWith("_at") || key.endsWith("_date");
    }

    private static boolean isDecimal(String value) {
        if (value == null || value.isBlank()) return false;
        try { new BigDecimal(value); return true; }
        catch (NumberFormatException ignored) { return false; }
    }

    private static String safeText(String value) {
        return value == null ? "" : value.replace('\r', ' ').replace('\n', ' ');
    }

    private static String pdfSafe(String value) {
        return safeText(value).replace("₹", "INR ").replace("·", "|").replaceAll("[^\\x20-\\x7E]", "?");
    }

    private static String sheetName(String title) {
        String value = title == null ? "StockFlow Report" : title.replaceAll("[\\[\\]:*?/\\\\]", " ").strip();
        if (value.isEmpty()) value = "StockFlow Report";
        return value.substring(0, Math.min(31, value.length()));
    }

    private static void mergeAcross(org.apache.poi.ss.usermodel.Sheet sheet, int row, int columns) {
        if (columns > 1) sheet.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(row, row, 0, columns - 1));
    }

    private record Styles(CellStyle brand, CellStyle title, CellStyle meta, CellStyle header,
                          CellStyle text, CellStyle number, CellStyle integer, CellStyle currency,
                          CellStyle dateOnly, CellStyle dateTime) { }
}
