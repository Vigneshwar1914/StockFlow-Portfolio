package com.stockflow.employee;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class Argon2PasswordEncoderTest {
    private final PasswordEncoder encoder = new PasswordEncoderConfiguration().passwordEncoder();

    @Test
    void storesArgon2idHashesAndMatchesOnlyTheExactUnnormalizedPassword() {
        String password = "  strong pass 😀 manager-generated  ";
        String encoded = encoder.encode(password);

        assertThat(encoded).startsWith("$argon2id$v=19$m=19456,t=2,p=1$").doesNotContain(password);
        assertThat(encoder.matches(password, encoded)).isTrue();
        assertThat(encoder.matches(password.strip(), encoded)).isFalse();
        assertThat(encoder.matches("wrong password that is long enough", encoded)).isFalse();
    }

    @Test
    void usesIndependentSaltsForIdenticalPasswords() {
        String password = "same password with unicode 😀";
        String firstHash = encoder.encode(password);
        String secondHash = encoder.encode(password);

        assertThat(firstHash).isNotEqualTo(secondHash);
        assertThat(encoder.matches(password, firstHash)).isTrue();
        assertThat(encoder.matches(password, secondHash)).isTrue();
    }

    @Test
    void measuresLocalArgon2idEncodingAndVerificationLatency() {
        String password = "local benchmark password for Argon2id";
        String warmup = encoder.encode(password);
        assertThat(encoder.matches(password, warmup)).isTrue();

        long[] encodeNanos = new long[5];
        long[] verifyNanos = new long[5];
        for (int i = 0; i < encodeNanos.length; i++) {
            long start = System.nanoTime();
            String encoded = encoder.encode(password);
            encodeNanos[i] = System.nanoTime() - start;
            start = System.nanoTime();
            assertThat(encoder.matches(password, encoded)).isTrue();
            verifyNanos[i] = System.nanoTime() - start;
        }
        Arrays.sort(encodeNanos);
        Arrays.sort(verifyNanos);
        System.out.printf("Argon2id local median: encode %.1f ms, verify %.1f ms (5 samples; excludes one warmup)%n",
                encodeNanos[2] / 1_000_000.0, verifyNanos[2] / 1_000_000.0);
    }
}
