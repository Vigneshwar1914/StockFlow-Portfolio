package com.stockflow.supplier;

import com.stockflow.catalogue.QuantityClassification;
import com.stockflow.catalogue.QuantityRules;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/** Exact MOQ/increment calculation using the offer's pinned product conversion snapshot. */
public final class PurchaseQuantityCalculator {
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private static final BigDecimal ONE = BigDecimal.ONE;

    private PurchaseQuantityCalculator() { }

    public static Result calculate(BigDecimal requiredBaseQuantity, BigDecimal conversionFactor,
                                   BigDecimal minimumOrderQuantity, BigDecimal orderIncrement,
                                   QuantityClassification baseUnitClassification,
                                   QuantityClassification purchaseUnitClassification) {
        quantity(requiredBaseQuantity, baseUnitClassification, "Required base quantity");
        quantity(minimumOrderQuantity, purchaseUnitClassification, "Minimum order quantity");
        quantity(orderIncrement, purchaseUnitClassification, "Order increment");
        decimal(conversionFactor, "Conversion factor");
        if (conversionFactor.signum() <= 0) throw new IllegalArgumentException("Conversion factor must be positive.");

        BigDecimal purchaseStep = orderIncrement;
        BigDecimal neededSteps = requiredBaseQuantity.divide(conversionFactor.multiply(purchaseStep), 0, RoundingMode.CEILING);
        BigDecimal minimumSteps = minimumOrderQuantity.divide(purchaseStep, 0, RoundingMode.CEILING);
        BigDecimal steps = neededSteps.max(minimumSteps);
        BigDecimal recommended = exact(steps.multiply(purchaseStep), "Recommended purchase quantity");
        quantity(recommended, purchaseUnitClassification, "Recommended purchase quantity");
        BigDecimal resultingBase = exact(recommended.multiply(conversionFactor), "Resulting base quantity");
        quantity(resultingBase, baseUnitClassification, "Resulting base quantity");
        BigDecimal additional = exact(resultingBase.subtract(requiredBaseQuantity), "Additional base quantity");
        if (additional.signum() < 0) throw new IllegalStateException("Purchase calculation produced an insufficient quantity.");
        return new Result(requiredBaseQuantity, recommended, resultingBase, additional);
    }

    private static void quantity(BigDecimal value, QuantityClassification classification, String label) {
        Objects.requireNonNull(classification, label + " classification is required.");
        decimal(value, label);
        if (value.signum() <= 0) throw new IllegalArgumentException(label + " must be positive.");
        try { QuantityRules.requireValid(value, classification); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException(label + " is invalid for its unit.", invalid); }
    }

    private static BigDecimal exact(BigDecimal value, String label) {
        decimal(value, label);
        return value.stripTrailingZeros();
    }

    private static void decimal(BigDecimal value, String label) {
        Objects.requireNonNull(value, label + " is required.");
        BigDecimal normalized = value.stripTrailingZeros();
        if (normalized.scale() > 6 || normalized.precision() > 19 || normalized.precision() - normalized.scale() > 13) {
            throw new IllegalArgumentException(label + " exceeds DECIMAL(19,6) precision.");
        }
    }

    public record Result(BigDecimal requiredBaseQuantity, BigDecimal recommendedPurchaseQuantity,
                         BigDecimal resultingBaseQuantity, BigDecimal additionalBaseQuantity) { }
}
