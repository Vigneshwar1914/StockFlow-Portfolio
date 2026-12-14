package com.stockflow.inventory;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InventoryAdjustmentCalculationsTest {
    @Test
    void reclassificationPreservesQuantityAndCarryingValue() {
        var change = InventoryAdjustmentCalculations.calculate(
                bd("10"), bd("100"), bd("-2"), bd("2"), bd("0"), null);
        assertThat(change.physicalDelta()).isEqualByComparingTo("0");
        assertThat(change.carryingValueDelta()).isEqualByComparingTo("0.000000");
    }

    @Test
    void positiveCorrectionRequiresCostAndAddsWeightedValue() {
        var change = InventoryAdjustmentCalculations.calculate(
                bd("10"), bd("100"), bd("3"), bd("0"), bd("0"), bd("12.50"));
        assertThat(change.carryingValueDelta()).isEqualByComparingTo("37.500000");
    }

    @Test
    void preventsCorrectionsThatReducePhysicalStockBelowZero() {
        assertThatThrownBy(() -> InventoryAdjustmentCalculations.calculate(
                bd("1"), bd("10"), bd("-1.1"), bd("0"), bd("0"), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static BigDecimal bd(String value) { return new BigDecimal(value); }
}
