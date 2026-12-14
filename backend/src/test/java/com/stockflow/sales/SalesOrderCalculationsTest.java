package com.stockflow.sales;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class SalesOrderCalculationsTest {
    @Test void calculatesDiscountThenGstForTaxExclusivePrice() {
        var result = SalesOrderCalculations.line(new BigDecimal("3"), new BigDecimal("100"),
                new BigDecimal("10"), new BigDecimal("18"));
        assertThat(result.netAmount()).isEqualByComparingTo("270.00");
        assertThat(result.taxAmount()).isEqualByComparingTo("48.60");
        assertThat(result.totalAmount()).isEqualByComparingTo("318.60");
    }
}
