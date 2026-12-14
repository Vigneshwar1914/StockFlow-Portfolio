package com.stockflow.catalogue;

import java.math.BigDecimal;
import java.util.Objects;

/** Validation rules for entered business quantities; persistence precision remains DECIMAL(19,6). */
public final class QuantityRules {
    private QuantityRules() { }

    public static void requireValid(BigDecimal quantity, QuantityClassification classification) {
        Objects.requireNonNull(quantity, "Quantity is required.");
        Objects.requireNonNull(classification, "Quantity classification is required.");
        int fractionalScale = Math.max(0, quantity.stripTrailingZeros().scale());
        if (classification == QuantityClassification.WHOLE && fractionalScale > 0) {
            throw new IllegalArgumentException("This unit only allows whole quantities.");
        }
        if (classification == QuantityClassification.DECIMAL && fractionalScale > 3) {
            throw new IllegalArgumentException("This unit allows at most three decimal places.");
        }
    }
}
