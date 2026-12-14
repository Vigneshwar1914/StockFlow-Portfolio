package com.stockflow.warehouse;

import jakarta.persistence.Column;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class WarehouseIdentityTest {
    @Test
    void warehouseCodeIsMappedAsNonUpdatableAndHasNoSetter() throws Exception {
        var code = Warehouse.class.getDeclaredField("code");

        assertThat(code.getAnnotation(Column.class).updatable()).isFalse();
        assertThat(Arrays.stream(Warehouse.class.getDeclaredMethods()).map(java.lang.reflect.Method::getName).toList())
                .doesNotContain("setCode", "setWarehouseCode");
    }

    @Test
    void createAndUpdateRequestsDoNotExposeWarehouseCode() {
        assertThat(Arrays.stream(WarehouseController.MasterRequest.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList())
                .doesNotContain("code", "warehouseCode");
        assertThat(Arrays.stream(WarehouseController.UpdateRequest.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList())
                .doesNotContain("code", "warehouseCode");
    }
}
