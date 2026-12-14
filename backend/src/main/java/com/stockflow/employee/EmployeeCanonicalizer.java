package com.stockflow.employee;

import java.util.Locale;
import java.util.Objects;

public final class EmployeeCanonicalizer {
    private EmployeeCanonicalizer() { }

    public static String employeeCode(String value) {
        return required(value, "Employee code").strip().toUpperCase(Locale.ROOT);
    }

    public static String email(String value) {
        return required(value, "Email").strip().toLowerCase(Locale.ROOT);
    }

    private static String required(String value, String field) {
        Objects.requireNonNull(value, field + " is required");
        if (value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }
}
