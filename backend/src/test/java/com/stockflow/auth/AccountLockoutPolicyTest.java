package com.stockflow.auth;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class AccountLockoutPolicyTest {
    private final AccountLockoutPolicy policy = new AccountLockoutPolicy();

    @Test
    void firstFourFailuresDoNotLockAccount() {
        for (int failure = 1; failure <= 4; failure++) {
            assertThat(policy.restrictionForFailure(failure)).isEmpty();
        }
    }

    @Test
    void appliesApprovedProgressionAndCapsAtFifteenMinutes() {
        assertThat(policy.restrictionForFailure(5)).isEqualTo(Optional.of(Duration.ofMinutes(1)));
        assertThat(policy.restrictionForFailure(6)).isEqualTo(Optional.of(Duration.ofMinutes(2)));
        assertThat(policy.restrictionForFailure(7)).isEqualTo(Optional.of(Duration.ofMinutes(4)));
        assertThat(policy.restrictionForFailure(8)).isEqualTo(Optional.of(Duration.ofMinutes(8)));
        assertThat(policy.restrictionForFailure(9)).isEqualTo(Optional.of(Duration.ofMinutes(12)));
        assertThat(policy.restrictionForFailure(10)).isEqualTo(Optional.of(Duration.ofMinutes(15)));
        assertThat(policy.restrictionForFailure(50)).isEqualTo(Optional.of(Duration.ofMinutes(15)));
    }

    @Test
    void rejectsNonPositiveFailureNumbers() {
        assertThat(policy.restrictionForFailure(0)).isEmpty();
        assertThat(policy.restrictionForFailure(-1)).isEmpty();
    }
}
