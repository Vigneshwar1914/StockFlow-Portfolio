package com.stockflow.supplier;

import com.stockflow.catalogue.QuantityClassification;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PurchaseQuantityCalculatorTest {
    @Test void roundsUpFromZeroToTheNextIncrementAfterApplyingMoq() {
        var result = PurchaseQuantityCalculator.calculate(new BigDecimal("65"), new BigDecimal("12"),
                new BigDecimal("5"), new BigDecimal("2"), QuantityClassification.WHOLE, QuantityClassification.WHOLE);
        assertThat(result.recommendedPurchaseQuantity()).isEqualByComparingTo("6");
        assertThat(result.resultingBaseQuantity()).isEqualByComparingTo("72");
        assertThat(result.additionalBaseQuantity()).isEqualByComparingTo("7");
    }

    @Test void moqNeedNotBeAnIncrementMultipleAndIncrementCountsFromZero() {
        var result = PurchaseQuantityCalculator.calculate(new BigDecimal("1"), BigDecimal.ONE,
                new BigDecimal("5"), new BigDecimal("2"), QuantityClassification.WHOLE, QuantityClassification.WHOLE);
        assertThat(result.recommendedPurchaseQuantity()).isEqualByComparingTo("6");
    }

    @Test void exactBoundaryDoesNotAddAnUnnecessaryIncrement() {
        var result = PurchaseQuantityCalculator.calculate(new BigDecimal("72"), new BigDecimal("12"),
                new BigDecimal("5"), new BigDecimal("2"), QuantityClassification.WHOLE, QuantityClassification.WHOLE);
        assertThat(result.recommendedPurchaseQuantity()).isEqualByComparingTo("6");
        assertThat(result.additionalBaseQuantity()).isEqualByComparingTo("0");
    }

    @Test void rejectsFractionalWholeUnitResultsAndExcessPrecisionWithoutRounding() {
        assertThatThrownBy(() -> PurchaseQuantityCalculator.calculate(new BigDecimal("1"), new BigDecimal("1.5"),
                BigDecimal.ONE, BigDecimal.ONE, QuantityClassification.WHOLE, QuantityClassification.WHOLE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PurchaseQuantityCalculator.calculate(new BigDecimal("1.0001"), BigDecimal.ONE,
                BigDecimal.ONE, BigDecimal.ONE, QuantityClassification.DECIMAL, QuantityClassification.DECIMAL))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void rejectsNonpositiveAndDecimalOverflowInputs() {
        assertThatThrownBy(() -> PurchaseQuantityCalculator.calculate(BigDecimal.ZERO, BigDecimal.ONE,
                BigDecimal.ONE, BigDecimal.ONE, QuantityClassification.WHOLE, QuantityClassification.WHOLE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PurchaseQuantityCalculator.calculate(new BigDecimal("1"), new BigDecimal("1"),
                new BigDecimal("10000000000000"), BigDecimal.ONE, QuantityClassification.WHOLE, QuantityClassification.WHOLE))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
