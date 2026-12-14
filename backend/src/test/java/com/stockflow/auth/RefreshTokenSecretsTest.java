package com.stockflow.auth;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class RefreshTokenSecretsTest {
    private final RefreshTokenSecrets secrets = new RefreshTokenSecrets();

    @Test
    void generatedTokenContainsAtLeast256BitsOfRandomness() {
        String token = secrets.generate();
        assertThat(token).matches("[A-Za-z0-9_-]{43}");
        assertThat(secrets.hash(token)).hasSize(32);
    }

    @Test
    void tokensAreOpaqueAndHashesAreDeterministicWithoutReturningTokenBytes() {
        String first = secrets.generate();
        String second = secrets.generate();
        assertThat(first).isNotEqualTo(second);
        assertThat(secrets.hash(first)).containsExactly(secrets.hash(first));
        assertThat(Arrays.equals(secrets.hash(first), secrets.hash(second))).isFalse();
    }
}
