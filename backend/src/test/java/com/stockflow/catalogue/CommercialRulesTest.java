package com.stockflow.catalogue;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CommercialRulesTest {
    @Test
    void exactMoneyAndGstDecimalInputsRejectExcessScaleAndOverflow() {
        assertThat(CommercialRules.money("12.340000")).isEqualTo(new BigDecimal("12.340000"));
        assertThatThrownBy(() -> CommercialRules.money("1.0000001")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommercialRules.money("10000000000000.000000")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommercialRules.rate("18.12345")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void gtinChecksumAndInternalIdentifiersHaveSeparateValidation() {
        for (int length : new int[] { 8, 12, 13, 14 }) {
            String value = validGtin(length);
            CommercialRules.requireBarcode("GTIN", value);
            assertThat(CommercialRules.canonicalBarcode("GTIN", value)).hasSize(14).endsWith(value);
        }
        assertThat(CommercialRules.canonicalBarcode("GTIN", "4006381333931")).isEqualTo("04006381333931");
        assertThat(CommercialRules.canonicalBarcode("GTIN", "04006381333931")).isEqualTo("04006381333931");
        assertThat(CommercialRules.canonicalBarcode("GTIN", "00000000")).isEqualTo("00000000000000");
        assertThat(CommercialRules.canonicalBarcode("INTERNAL", "00001-A")).isEqualTo("00001-A");
        CommercialRules.requireBarcode("INTERNAL", "00001-A");
        assertThatThrownBy(() -> CommercialRules.canonicalBarcode("GTIN", "4006381333932"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommercialRules.canonicalBarcode("GTIN", "123456789"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommercialRules.requireBarcode("GTIN", "4006381333932"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommercialRules.requireBarcode("INTERNAL", "   "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void taxClassificationDistinguishesUnconfiguredFromZeroTax() {
        CommercialRules.requireTax("UNCONFIGURED", null, null);
        CommercialRules.requireTax("TAXABLE", new BigDecimal("100.0000"), null);
        CommercialRules.requireTax("NIL_RATED", new BigDecimal("0.0000"), null);
        CommercialRules.requireTax("EXEMPT", new BigDecimal("0.0000"), "0123");
        assertThatThrownBy(() -> CommercialRules.rate("100.0001")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommercialRules.rate("999.9999")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommercialRules.rate("-0.0001")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommercialRules.requireTax("TAXABLE", BigDecimal.ZERO, "0123"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommercialRules.requireTax("EXEMPT", BigDecimal.ZERO, "12345"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommercialRules.factor("0")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommercialRules.factor("-1")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void conversionUsesExactDecimalArithmeticAndUnitQuantityRules() {
        assertThat(CommercialRules.convertQuantity(new BigDecimal("5"), QuantityClassification.WHOLE,
                new BigDecimal("12.000000"), QuantityClassification.WHOLE)).isEqualByComparingTo("60");
        assertThatThrownBy(() -> CommercialRules.convertQuantity(new BigDecimal("1"), QuantityClassification.WHOLE,
                new BigDecimal("0.500000"), QuantityClassification.WHOLE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommercialRules.convertQuantity(new BigDecimal("1.0001"), QuantityClassification.DECIMAL,
                new BigDecimal("1.000001"), QuantityClassification.DECIMAL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommercialRules.convertQuantity(new BigDecimal("99999999999999"), QuantityClassification.WHOLE,
                new BigDecimal("9999999999999.999999"), QuantityClassification.DECIMAL)).isInstanceOf(IllegalArgumentException.class);
    }

    private static String validGtin(int length) {
        String data = "0".repeat(length - 1);
        int sum = 0;
        for (int i = data.length() - 1, weight = 3; i >= 0; i--, weight = 4 - weight) sum += (data.charAt(i) - '0') * weight;
        return data + ((10 - sum % 10) % 10);
    }
}
