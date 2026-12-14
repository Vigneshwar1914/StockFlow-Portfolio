package com.stockflow.supplier;

import java.util.Set;

/** Offline GSTIN syntax/check digit validation; it does not verify government registration or identity. */
public final class GstinValidator {
    private static final Set<String> STATE_CODES = Set.of(
            "01", "02", "03", "04", "05", "06", "07", "08", "09", "10", "11", "12", "13",
            "14", "15", "16", "17", "18", "19", "20", "21", "22", "23", "24", "26", "27",
            "28", "29", "30", "31", "32", "33", "34", "35", "36", "37", "38", "97");
    private static final String ALPHANUM = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";

    private GstinValidator() { }

    public static String normalizeAndValidate(String input) {
        if (input == null) throw new IllegalArgumentException("GSTIN is required for registered suppliers.");
        String value = input.strip().toUpperCase(java.util.Locale.ROOT);
        if (!value.matches("[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][0-9A-Z]Z[0-9A-Z]")) {
            throw new IllegalArgumentException("GSTIN must use the supported 15-character domestic format.");
        }
        if (!STATE_CODES.contains(value.substring(0, 2))) {
            throw new IllegalArgumentException("GSTIN contains an unsupported state code.");
        }
        if (checkDigit(value.substring(0, 14)) != value.charAt(14)) {
            throw new IllegalArgumentException("GSTIN check digit is invalid.");
        }
        return value;
    }

    private static char checkDigit(String firstFourteen) {
        int sum = 0;
        for (int i = 0; i < firstFourteen.length(); i++) {
            int product = ALPHANUM.indexOf(firstFourteen.charAt(i)) * ((i % 2 == 0) ? 1 : 2);
            sum += product / 36 + product % 36;
        }
        return ALPHANUM.charAt((36 - sum % 36) % 36);
    }
}
