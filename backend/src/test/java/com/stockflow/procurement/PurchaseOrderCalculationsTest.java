package com.stockflow.procurement;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class PurchaseOrderCalculationsTest {
    @Test
    void appliesDiscountAndGstToTaxExclusiveOfferAndConvertsInventoryCostToBaseUnit() {
        var result=PurchaseOrderCalculations.line(new BigDecimal("10"),new BigDecimal("100"),"TAX_EXCLUSIVE",
                new BigDecimal("10"),new BigDecimal("18"),new BigDecimal("12"));
        assertThat(result.netAmount()).isEqualByComparingTo("900.00");
        assertThat(result.taxAmount()).isEqualByComparingTo("162.00");
        assertThat(result.totalAmount()).isEqualByComparingTo("1062.00");
        assertThat(result.baseUnitCost()).isEqualByComparingTo("7.500000");
    }

    @Test
    void extractsGstFromTaxInclusiveQuotationBeforeDiscount() {
        var result=PurchaseOrderCalculations.line(new BigDecimal("2"),new BigDecimal("118"),"TAX_INCLUSIVE",
                new BigDecimal("0"),new BigDecimal("18"),BigDecimal.ONE);
        assertThat(result.netAmount()).isEqualByComparingTo("200.00");
        assertThat(result.taxAmount()).isEqualByComparingTo("36.00");
        assertThat(result.totalAmount()).isEqualByComparingTo("236.00");
        assertThat(result.baseUnitCost()).isEqualByComparingTo("100.000000");
    }
}
