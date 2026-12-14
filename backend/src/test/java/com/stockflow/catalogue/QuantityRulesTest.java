package com.stockflow.catalogue;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QuantityRulesTest {
    @Test
    void wholeUnitsRejectFractionalQuantities() {
        assertThatThrownBy(() -> QuantityRules.requireValid(new BigDecimal("1.25"), QuantityClassification.WHOLE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void decimalUnitsAllowUpToThreeFractionalPlacesWithoutRounding() {
        assertThatCode(() -> QuantityRules.requireValid(new BigDecimal("1.234"), QuantityClassification.DECIMAL))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> QuantityRules.requireValid(new BigDecimal("1.2341"), QuantityClassification.DECIMAL))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void wholeValueWithTrailingZeroScaleIsAccepted() {
        assertThatCode(() -> QuantityRules.requireValid(new BigDecimal("2.0000"), QuantityClassification.WHOLE))
                .doesNotThrowAnyException();
    }
}
