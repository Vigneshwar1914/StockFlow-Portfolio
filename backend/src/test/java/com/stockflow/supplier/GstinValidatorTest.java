package com.stockflow.supplier;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GstinValidatorTest {
    @Test void normalizesAndValidatesKnownGstin() {
        assertEquals("27AAPFU0939F1ZV", GstinValidator.normalizeAndValidate("27aapfu0939f1zv"));
    }

    @Test void rejectsUnsupportedStateAndInvalidChecksum() {
        assertThrows(IllegalArgumentException.class, () -> GstinValidator.normalizeAndValidate("99AAPFU0939F1ZV"));
        assertThrows(IllegalArgumentException.class, () -> GstinValidator.normalizeAndValidate("27AAPFU0939F1ZA"));
    }
}
