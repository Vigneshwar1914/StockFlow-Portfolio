package com.stockflow.inventory;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class InventoryBalanceContractTest {
    @Test
    void balanceReadModelExposesTheVersionRequiredByConditionalInventoryWrites() {
        assertThat(Arrays.stream(InventoryQueryService.Balance.class.getRecordComponents())
                .map(component -> component.getName()))
                .contains("balanceVersion", "productName", "productSku", "baseUnitCode");
        assertThat(Arrays.stream(InventoryQueryService.Movement.class.getRecordComponents())
                .map(component -> component.getName()))
                .contains("productName", "productSku", "baseUnitCode");
    }
}
