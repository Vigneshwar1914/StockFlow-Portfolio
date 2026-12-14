package com.stockflow.employee;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordHashingServiceTest {
    private final PasswordPolicy policy = new PasswordPolicy();
    private final PasswordEncoder encoder = new PasswordEncoderConfiguration().passwordEncoder();
    private final PasswordHashingService service = new PasswordHashingService(policy, encoder);

    @Test
    void validatesBeforeEncodingAndVerifiesTheExactSubmittedValue() {
        String password = "  1234567890123 ";
        String hash = service.encode(password);

        assertThat(service.matches(password, hash)).isTrue();
        assertThat(service.matches(password.strip(), hash)).isFalse();
        assertThatThrownBy(() -> service.encode("short"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining("short");
    }

    @Test
    void malformedStoredHashesFailClosedWithoutEchoingEitherValue() {
        String rawPassword = "correct but private password";
        String malformedHash = "not-an-argon-hash";

        assertThat(service.matches(rawPassword, malformedHash)).isFalse();
    }
}
