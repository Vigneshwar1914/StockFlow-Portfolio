package com.stockflow.inventory;

import org.springframework.stereotype.Component;

/** Only approved opening stock and approved purchase-order goods receipts are enabled. */
@Component
public class InventoryPostingAvailability {
    /** Every other inventory posting workflow remains closed. */
    public boolean enabled(InventoryPostingService.MovementType type) {
        return type == InventoryPostingService.MovementType.OPENING_STOCK
                || type == InventoryPostingService.MovementType.RECEIPT;
    }
}
