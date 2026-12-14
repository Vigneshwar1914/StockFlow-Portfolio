package com.stockflow.auth;

import com.stockflow.employee.PasswordHashingService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.util.Base64;

/** One process-local hash used only to keep unknown/ineligible email failures near the normal verification cost. */
@Component
final class DummyPasswordHash {
    private final String encoded;

    DummyPasswordHash(PasswordEncoder encoder) {
        byte[] randomPassword = new byte[32];
        new SecureRandom().nextBytes(randomPassword);
        this.encoded = encoder.encode(Base64.getEncoder().encodeToString(randomPassword));
        java.util.Arrays.fill(randomPassword, (byte) 0);
    }

    boolean matches(String candidate, PasswordHashingService hashing) {
        return candidate != null && hashing.matches(candidate, encoded);
    }
}
