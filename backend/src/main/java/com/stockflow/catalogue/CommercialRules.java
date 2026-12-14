package com.stockflow.catalogue;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.Set;

/** Exact input rules for product commercial configuration. */
final class CommercialRules {
    private static final BigDecimal MONEY_MAX = new BigDecimal("9999999999999.999999");
    private static final BigDecimal RATE_MAX = new BigDecimal("100.0000");
    private static final Set<String> BARCODE_TYPES = Set.of("GTIN", "INTERNAL");
    private CommercialRules() { }

    static BigDecimal money(String text) {
        BigDecimal value = decimal(text, "Price");
        if (value.scale() > 6 || value.precision() - value.scale() > 13 || value.abs().compareTo(MONEY_MAX) > 0)
            throw new IllegalArgumentException("Price must fit DECIMAL(19,6) without rounding.");
        if (value.signum() < 0) throw new IllegalArgumentException("Price cannot be negative.");
        return value.setScale(6);
    }

    static BigDecimal factor(String text) {
        BigDecimal value = money(text);
        if (value.signum() <= 0) throw new IllegalArgumentException("Conversion factor must be positive.");
        return value.setScale(6);
    }

    static BigDecimal convertQuantity(BigDecimal entered, QuantityClassification enteredUnit,
                                      BigDecimal factor, QuantityClassification baseUnit) {
        QuantityRules.requireValid(entered, enteredUnit);
        if (entered.signum() <= 0) throw new IllegalArgumentException("Quantity must be positive.");
        BigDecimal converted;
        try { converted = entered.multiply(factor).setScale(6, RoundingMode.UNNECESSARY); }
        catch (ArithmeticException precisionLoss) { throw new IllegalArgumentException("Converted quantity exceeds six decimal places."); }
        if (converted.precision() > 19) throw new IllegalArgumentException("Converted quantity exceeds DECIMAL(19,6).");
        QuantityRules.requireValid(converted, baseUnit);
        return converted;
    }

    static BigDecimal rate(String text) {
        BigDecimal value = decimal(text, "GST rate");
        if (value.scale() > 4 || value.precision() - value.scale() > 3 || value.signum() < 0 || value.compareTo(RATE_MAX) > 0)
            throw new IllegalArgumentException("GST rate must fit DECIMAL(7,4) without rounding.");
        return value.setScale(4);
    }

    static void requireTax(String treatment, BigDecimal rate, String hsn) {
        if (treatment == null || treatment.equals("UNCONFIGURED")) {
            if (rate != null || hsn != null) throw new IllegalArgumentException("Unconfigured tax cannot include a rate or HSN.");
            return;
        }
        if (!Set.of("TAXABLE", "NIL_RATED", "EXEMPT").contains(treatment)) throw new IllegalArgumentException("Unsupported tax treatment.");
        if (treatment.equals("TAXABLE") && (rate == null || rate.signum() <= 0))
            throw new IllegalArgumentException("Taxable products require a positive GST rate.");
        if (!treatment.equals("TAXABLE") && (rate == null || rate.signum() != 0))
            throw new IllegalArgumentException("Nil-rated and exempt products require a zero GST rate.");
        if (hsn != null && !hsn.matches("[0-9]{4}|[0-9]{6}|[0-9]{8}"))
            throw new IllegalArgumentException("HSN must contain 4, 6 or 8 digits.");
    }

    static String barcodeType(String type) {
        if (type == null) throw new IllegalArgumentException("Barcode type is required.");
        String result = type.strip().toUpperCase(Locale.ROOT);
        if (!BARCODE_TYPES.contains(result)) throw new IllegalArgumentException("Barcode type must be GTIN or INTERNAL.");
        return result;
    }

    static void requireBarcode(String type, String value) {
        type = barcodeType(type);
        if (value == null || !value.equals(value.strip()) || value.isBlank()) throw new IllegalArgumentException("Barcode is required and cannot contain surrounding whitespace.");
        if (type.equals("INTERNAL")) {
            if (value.length() > 64 || !value.matches("[A-Za-z0-9._/-]{1,64}")) throw new IllegalArgumentException("Internal barcode must use up to 64 letters, digits, dot, underscore, slash or hyphen.");
            return;
        }
        if (!value.matches("[0-9]{8}|[0-9]{12}|[0-9]{13}|[0-9]{14}")) throw new IllegalArgumentException("GTIN must contain 8, 12, 13 or 14 digits.");
        int sum = 0;
        for (int i = value.length() - 2, weight = 3; i >= 0; i--, weight = 4 - weight) sum += (value.charAt(i) - '0') * weight;
        int check = (10 - sum % 10) % 10;
        if (check != value.charAt(value.length() - 1) - '0') throw new IllegalArgumentException("GTIN check digit is invalid.");
    }

    static String canonicalBarcode(String type, String value) {
        type = barcodeType(type);
        requireBarcode(type, value);
        return type.equals("GTIN") ? "0".repeat(14 - value.length()) + value : value;
    }

    static String reason(String reason) {
        if (reason == null || reason.isBlank() || reason.strip().length() > 2000) throw new IllegalArgumentException("A reason of at most 2000 characters is required.");
        return reason.strip();
    }

    private static BigDecimal decimal(String text, String label) {
        if (text == null || !text.matches("[0-9]+(?:\\.[0-9]+)?")) throw new IllegalArgumentException(label + " must be an exact non-negative decimal string.");
        try { return new BigDecimal(text); }
        catch (NumberFormatException invalid) { throw new IllegalArgumentException(label + " is invalid."); }
    }
}
