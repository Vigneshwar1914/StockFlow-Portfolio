package com.stockflow.inventory;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class InventoryPostingAvailabilityTest {
    private final InventoryPostingAvailability availability = new InventoryPostingAvailability();

    @Test
    void enablesOnlyApprovedOpeningStockWorkflow() {
        assertThat(availability.enabled(InventoryPostingService.MovementType.OPENING_STOCK)).isTrue();
        assertThat(availability.enabled(InventoryPostingService.MovementType.RECEIPT)).isTrue();
        for (var type : InventoryPostingService.MovementType.values()) {
            if (type != InventoryPostingService.MovementType.OPENING_STOCK && type != InventoryPostingService.MovementType.RECEIPT) {
                assertThat(availability.enabled(type)).as("%s remains disabled", type).isFalse();
            }
        }
    }
}
