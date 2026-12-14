package com.stockflow.employee;

import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EmployeeCanonicalizerTest {
    @Test
    void employeeCodesAreTrimmedAndUppercasedIndependentOfDefaultLocale() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertThat(EmployeeCanonicalizer.employeeCode("  sf-i1  ")).isEqualTo("SF-I1");
        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    void emailsAreTrimmedAndLowercasedIndependentOfDefaultLocale() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertThat(EmployeeCanonicalizer.email("  I.Example@STOCKFLOW.COM ")).isEqualTo("i.example@stockflow.com");
        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    void blankIdentifiersAreRejected() {
        assertThatThrownBy(() -> EmployeeCanonicalizer.employeeCode("  "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> EmployeeCanonicalizer.email("  "))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
