package com.stockflow.inventory;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WeightedAverageCostingTest {
    @Test void receiptBlendsValueAndRoundsToSixDecimalPlaces() {
        var result = WeightedAverageCosting.receive(new BigDecimal("10"), new BigDecimal("25.000000"),
                new BigDecimal("3"), new BigDecimal("4.333333"));
        assertThat(result.valueDelta()).isEqualByComparingTo("12.999999");
        assertThat(result.valueAfter()).isEqualByComparingTo("37.999999");
        assertThat(result.averageUnitCost()).isEqualByComparingTo("2.923077");
    }

    @Test void issueUsesCurrentWeightedAverageAndFinalIssueClearsResidualValue() {
        assertThat(WeightedAverageCosting.issue(new BigDecimal("3"), new BigDecimal("10.000000"),
                new BigDecimal("1")).valueDelta()).isEqualByComparingTo("-3.333333");
        assertThat(WeightedAverageCosting.issue(new BigDecimal("3"), new BigDecimal("10.000000"),
                new BigDecimal("3")).valueDelta()).isEqualByComparingTo("-10.000000");
    }

    @Test void rejectsInvalidAndOverdrawnQuantities() {
        assertThatThrownBy(() -> WeightedAverageCosting.receive(BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ONE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WeightedAverageCosting.issue(new BigDecimal("2"), new BigDecimal("1"),
                new BigDecimal("3"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WeightedAverageCosting.issue(BigDecimal.ZERO, BigDecimal.ONE,
                BigDecimal.ONE)).isInstanceOf(IllegalArgumentException.class);
    }
}
