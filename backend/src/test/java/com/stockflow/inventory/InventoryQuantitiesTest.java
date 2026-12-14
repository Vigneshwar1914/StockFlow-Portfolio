package com.stockflow.inventory;

import com.stockflow.catalogue.QuantityClassification;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InventoryQuantitiesTest {
    @Test
    void validatesExactQuantityScaleAndWholeUnitRules() {
        assertThat(InventoryQuantities.delta(new BigDecimal("1.250"), QuantityClassification.DECIMAL))
                .isEqualByComparingTo("1.250000");
        assertThat(InventoryQuantities.delta(new BigDecimal("3"), QuantityClassification.WHOLE))
                .isEqualByComparingTo("3.000000");
        assertThatThrownBy(() -> InventoryQuantities.delta(new BigDecimal("1.2345"), QuantityClassification.DECIMAL))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> InventoryQuantities.delta(new BigDecimal("1.5"), QuantityClassification.WHOLE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> InventoryQuantities.delta(new BigDecimal("10000000000000"), QuantityClassification.DECIMAL))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNegativeBucketsAndPhysicalOverflowWithoutRounding() {
        assertThatThrownBy(() -> InventoryQuantities.after(new BigDecimal("1.000000"), new BigDecimal("-1.000001")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(InventoryQuantities.physical(new BigDecimal("1"), new BigDecimal("2"), new BigDecimal("3")))
                .isEqualByComparingTo("6.000000");
        assertThatThrownBy(() -> InventoryQuantities.physical(new BigDecimal("9999999999999.999999"), BigDecimal.ONE, BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
