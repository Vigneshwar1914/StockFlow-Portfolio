package com.stockflow.inventory;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/** Small exact-value costing helper for the project's single-currency weighted-average policy. */
public final class WeightedAverageCosting {
    private static final int SCALE = 6;
    private static final RoundingMode ROUNDING = RoundingMode.HALF_UP;

    private WeightedAverageCosting() { }

    public static Valuation receive(BigDecimal quantityBefore, BigDecimal valueBefore, BigDecimal quantity,
                             BigDecimal unitCost) {
        requireQuantity(quantityBefore, true);
        requireQuantity(quantity, false);
        requireMoney(unitCost, "Unit cost");
        if (unitCost.signum() < 0) throw new IllegalArgumentException("Unit cost cannot be negative.");
        BigDecimal before = quantityBefore.signum() == 0 ? zero() : requiredValue(valueBefore);
        BigDecimal delta = bounded(quantity.multiply(unitCost).setScale(SCALE, ROUNDING), "Receipt value");
        BigDecimal afterValue = bounded(before.add(delta), "Carrying value");
        BigDecimal afterQuantity = quantityBefore.add(quantity);
        return new Valuation(delta, afterValue, afterValue.divide(afterQuantity, SCALE, ROUNDING));
    }

    public static Valuation issue(BigDecimal quantityBefore, BigDecimal valueBefore, BigDecimal quantity) {
        requireQuantity(quantityBefore, false);
        requireQuantity(quantity, false);
        BigDecimal before = requiredValue(valueBefore);
        if (quantity.compareTo(quantityBefore) > 0) throw new IllegalArgumentException("Issue exceeds physical stock.");
        BigDecimal delta = quantity.compareTo(quantityBefore) == 0
                ? before.negate() : before.multiply(quantity).divide(quantityBefore, SCALE, ROUNDING).negate();
        BigDecimal after = bounded(before.add(delta), "Carrying value");
        return new Valuation(delta, after, after.signum() == 0 ? zero() : after.divide(quantityBefore.subtract(quantity), SCALE, ROUNDING));
    }

    private static BigDecimal requiredValue(BigDecimal value) {
        if (value == null || value.signum() < 0) throw new IllegalArgumentException("A nonnegative established carrying value is required.");
        return bounded(value.setScale(SCALE, RoundingMode.UNNECESSARY), "Carrying value");
    }

    private static void requireQuantity(BigDecimal value, boolean zeroAllowed) {
        Objects.requireNonNull(value, "Quantity is required.");
        if ((zeroAllowed ? value.signum() < 0 : value.signum() <= 0)
                || value.scale() > 6 && value.stripTrailingZeros().scale() > 6
                || value.abs().compareTo(InventoryQuantities.MAX) > 0) {
            throw new IllegalArgumentException("Quantity must be positive, fit DECIMAL(19,6), and not require rounding.");
        }
    }

    private static void requireMoney(BigDecimal value, String field) {
        Objects.requireNonNull(value, field + " is required.");
        if (value.scale() > 6 && value.stripTrailingZeros().scale() > 6
                || value.abs().compareTo(InventoryQuantities.MAX) > 0) {
            throw new IllegalArgumentException(field + " must fit DECIMAL(19,6) without rounding.");
        }
    }

    private static BigDecimal bounded(BigDecimal value, String field) {
        if (value.abs().compareTo(InventoryQuantities.MAX) > 0) throw new IllegalArgumentException(field + " exceeds DECIMAL(19,6).");
        return value.setScale(SCALE, RoundingMode.UNNECESSARY);
    }

    private static BigDecimal zero() { return BigDecimal.ZERO.setScale(SCALE); }
    public record Valuation(BigDecimal valueDelta, BigDecimal valueAfter, BigDecimal averageUnitCost) { }
}
