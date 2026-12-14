package com.stockflow.inventory;

import java.math.BigDecimal;
import java.util.Objects;

/** Quantity and carrying-value rules for approved stock corrections. */
public final class InventoryAdjustmentCalculations {
    private InventoryAdjustmentCalculations() { }

    public static Change calculate(BigDecimal physicalBefore, BigDecimal valueBefore,
                                   BigDecimal sellableDelta, BigDecimal damagedDelta,
                                   BigDecimal quarantinedDelta, BigDecimal unitCost) {
        Objects.requireNonNull(physicalBefore, "Physical quantity is required.");
        Objects.requireNonNull(sellableDelta, "Sellable delta is required.");
        Objects.requireNonNull(damagedDelta, "Damaged delta is required.");
        Objects.requireNonNull(quarantinedDelta, "Quarantined delta is required.");
        BigDecimal physicalDelta = sellableDelta.add(damagedDelta).add(quarantinedDelta);
        if (physicalDelta.signum() == 0) {
            return new Change(physicalDelta, BigDecimal.ZERO.setScale(6));
        }
        BigDecimal valueDelta;
        if (physicalDelta.signum() > 0) {
            if (unitCost == null) throw new IllegalArgumentException("Unit cost is required when adding physical stock.");
            valueDelta = WeightedAverageCosting.receive(physicalBefore, valueBefore, physicalDelta, unitCost).valueDelta();
        } else {
            if (unitCost != null) throw new IllegalArgumentException("Unit cost is not accepted when removing physical stock.");
            valueDelta = WeightedAverageCosting.issue(physicalBefore, valueBefore, physicalDelta.negate()).valueDelta();
        }
        return new Change(physicalDelta, valueDelta);
    }

    public record Change(BigDecimal physicalDelta, BigDecimal carryingValueDelta) { }
}
