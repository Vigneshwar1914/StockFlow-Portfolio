package com.stockflow.employee;

import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public final class PasswordPolicy {
    public static final int MIN_CODE_POINTS = 15;
    public static final int MAX_CODE_POINTS = 128;

    private final Set<String> blocklist = loadBlocklist();

    public void validate(String password) {
        if (password == null) {
            throw new IllegalArgumentException("Password is required.");
        }
        int length = codePointLength(password);
        if (length < MIN_CODE_POINTS || length > MAX_CODE_POINTS) {
            throw new IllegalArgumentException("Password length must be between 15 and 128 characters.");
        }
        if (blocklist.contains(password.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Choose a password that is not commonly used.");
        }
    }

    public int codePointLength(String password) {
        return password.codePointCount(0, password.length());
    }

    private static Set<String> loadBlocklist() {
        try (var stream = PasswordPolicy.class.getResourceAsStream("/password-blocklist.txt")) {
            if (stream == null) {
                throw new IllegalStateException("The local password blocklist is missing.");
            }
            try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                return reader.lines().map(String::strip).filter(line -> !line.isEmpty())
                        .map(line -> line.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
            }
        } catch (IOException exception) {
            throw new IllegalStateException("The local password blocklist could not be loaded.", exception);
        }
    }
}
