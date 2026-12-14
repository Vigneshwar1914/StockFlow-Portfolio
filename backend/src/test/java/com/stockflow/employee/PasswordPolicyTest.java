package com.stockflow.employee;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordPolicyTest {
    private final PasswordPolicy policy = new PasswordPolicy();

    @Test
    void acceptsFifteenAndOneHundredTwentyEightUnicodeCodePointsIncludingSpaces() {
        assertThatCode(() -> policy.validate(" 1234567890123 ")).doesNotThrowAnyException();
        assertThatCode(() -> policy.validate("😀密码é".repeat(4))).doesNotThrowAnyException();
        assertThatCode(() -> policy.validate(" ".repeat(128))).doesNotThrowAnyException();
        assertThat(policy.codePointLength("😀".repeat(15))).isEqualTo(15);
    }

    @Test
    void rejectsPasswordsOutsideTheCodePointLengthRange() {
        assertThatThrownBy(() -> policy.validate("😀".repeat(14))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> policy.validate("😀".repeat(129))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsCaseVariantsOfLocallyBlocklistedPasswordsWithoutEchoingInput() {
        String compromised = "CorrectHorseBatteryStaple";
        assertThatThrownBy(() -> policy.validate(compromised))
                .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining(compromised);
    }

    @Test
    void rejectsNullWithoutIncludingAnySuppliedSecretInTheError() {
        assertThatThrownBy(() -> policy.validate(null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Password is required.");
    }
}
