package db.migration;

import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

/** Preflights existing business rows before the atomic V16 schema alteration. */
public class V16__canonical_gtin_and_gst_rate_bounds extends BaseJavaMigration {
    private static final BigDecimal GST_MAX = new BigDecimal("100.0000");

    @Override
    public void migrate(Context context) throws Exception {
        try (var preflightStatement = context.getConnection().createStatement();
             var rows = preflightStatement.executeQuery("""
                     SELECT id,primary_barcode,primary_barcode_type,tax_treatment,gst_rate,hsn_code
                     FROM products ORDER BY id
                     """)) {
            preflight(rows);
        }
        try (var statement = context.getConnection().createStatement()) {
            statement.execute("""
                    ALTER TABLE products
                        ADD COLUMN canonical_gtin VARCHAR(14) CHARACTER SET ascii COLLATE ascii_bin
                            GENERATED ALWAYS AS (CASE WHEN primary_barcode_type='GTIN' THEN LPAD(primary_barcode,14,'0') ELSE NULL END) STORED,
                        ADD CONSTRAINT uq_products_canonical_gtin UNIQUE (canonical_gtin),
                        DROP CHECK ck_products_tax_configuration,
                        ADD CONSTRAINT ck_products_tax_configuration CHECK (
                            (tax_treatment='UNCONFIGURED' AND gst_rate IS NULL AND hsn_code IS NULL) OR
                            (tax_treatment='TAXABLE' AND gst_rate IS NOT NULL AND gst_rate>0 AND gst_rate<=100.0000 AND (hsn_code IS NULL OR hsn_code REGEXP '^[0-9]{4}([0-9]{2})?([0-9]{2})?$')) OR
                            (tax_treatment IN ('NIL_RATED','EXEMPT') AND gst_rate IS NOT NULL AND gst_rate=0 AND (hsn_code IS NULL OR hsn_code REGEXP '^[0-9]{4}([0-9]{2})?([0-9]{2})?$')))
                    """);
        }
    }

    static void preflight(ResultSet rows) throws SQLException {
        Map<String, String> gtinOwners = new HashMap<>();
        StringBuilder problems = new StringBuilder();
        int issueCount = 0;
        try (rows) {
            while (rows.next()) {
                String id = hex(rows.getBytes("id"));
                String value = rows.getString("primary_barcode");
                String type = rows.getString("primary_barcode_type");
                if ("GTIN".equals(type) && value != null) {
                    if (!validGtin(value)) {
                        issue(problems, ++issueCount, "invalid GTIN format/check digit on product " + id);
                    } else {
                        String canonical = "0".repeat(14 - value.length()) + value;
                        String owner = gtinOwners.putIfAbsent(canonical, id);
                        if (owner != null) issue(problems, ++issueCount,
                                "equivalent GTIN " + canonical + " is assigned to products " + owner + " and " + id);
                    }
                }

                String treatment = rows.getString("tax_treatment");
                BigDecimal rate = rows.getBigDecimal("gst_rate");
                String hsn = rows.getString("hsn_code");
                boolean validTax = switch (treatment == null ? "" : treatment) {
                    case "UNCONFIGURED" -> rate == null && hsn == null;
                    case "TAXABLE" -> rate != null && rate.signum() > 0 && rate.compareTo(GST_MAX) <= 0;
                    case "NIL_RATED", "EXEMPT" -> rate != null && rate.signum() == 0;
                    default -> false;
                };
                if (!validTax) issue(problems, ++issueCount,
                        "invalid GST treatment/rate configuration on product " + id + " (" + treatment + ", " + rate + ")");
            }
        }
        if (issueCount > 0) {
            if (issueCount > 20) problems.append("; and ").append(issueCount - 20).append(" more issue(s)");
            throw new FlywayException("V16 preflight stopped before schema changes: " + problems
                    + ". Resolve the listed product rows and retry; no data was modified.");
        }
    }

    private static boolean validGtin(String value) {
        if (!value.matches("[0-9]{8}|[0-9]{12}|[0-9]{13}|[0-9]{14}")) return false;
        int sum = 0;
        for (int i = value.length() - 2, weight = 3; i >= 0; i--, weight = 4 - weight)
            sum += (value.charAt(i) - '0') * weight;
        return (10 - sum % 10) % 10 == value.charAt(value.length() - 1) - '0';
    }

    private static void issue(StringBuilder output, int count, String message) {
        if (count <= 20) {
            if (!output.isEmpty()) output.append("; ");
            output.append(message);
        }
    }

    private static String hex(byte[] value) {
        var result = new StringBuilder(value.length * 2);
        for (byte item : value) result.append(String.format("%02X", item));
        return result.toString();
    }
}
