package com.stockflow.inventory;

import com.stockflow.catalogue.QuantityClassification;
import com.stockflow.catalogue.QuantityRules;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/** Exact DECIMAL(19,6) rules shared by the inventory posting boundary. */
final class InventoryQuantities {
    static final BigDecimal MAX = new BigDecimal("9999999999999.999999");
    private static final BigDecimal ZERO = new BigDecimal("0.000000");

    private InventoryQuantities() { }

    static BigDecimal delta(BigDecimal value, QuantityClassification classification) {
        Objects.requireNonNull(value, "Every stock bucket delta is required.");
        QuantityRules.requireValid(value.abs(), classification);
        if (value.abs().compareTo(MAX) > 0 || value.scale() > 6 && value.stripTrailingZeros().scale() > 6) {
            throw new IllegalArgumentException("Quantity must fit DECIMAL(19,6) without rounding.");
        }
        try {
            return value.setScale(6, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException invalidScale) {
            throw new IllegalArgumentException("Quantity must fit DECIMAL(19,6) without rounding.", invalidScale);
        }
    }

    static BigDecimal after(BigDecimal before, BigDecimal delta) {
        BigDecimal result = before.add(delta);
        requireStored(result, "Stock bucket quantity");
        if (result.signum() < 0) throw new IllegalArgumentException("A stock bucket cannot become negative.");
        return result.setScale(6, RoundingMode.UNNECESSARY);
    }

    static BigDecimal physical(BigDecimal sellable, BigDecimal damaged, BigDecimal quarantined) {
        requireNonnegativeStored(sellable, "Sellable quantity");
        requireNonnegativeStored(damaged, "Damaged quantity");
        requireNonnegativeStored(quarantined, "Quarantined quantity");
        BigDecimal total = sellable.add(damaged).add(quarantined);
        requireStored(total, "Physical quantity");
        return total.setScale(6, RoundingMode.UNNECESSARY);
    }

    private static void requireNonnegativeStored(BigDecimal value, String name) {
        requireStored(value, name);
        if (value.signum() < 0) throw new IllegalArgumentException(name + " cannot be negative.");
    }

    private static void requireStored(BigDecimal value, String name) {
        Objects.requireNonNull(value, name + " is required.");
        if (value.abs().compareTo(MAX) > 0 || value.scale() > 6 && value.stripTrailingZeros().scale() > 6) {
            throw new IllegalArgumentException(name + " must fit DECIMAL(19,6) without rounding.");
        }
    }
}
