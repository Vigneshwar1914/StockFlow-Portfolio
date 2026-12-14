package com.stockflow.auth;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/** Approved progressive restriction schedule for consecutive failed employee logins. */
@Component
public final class AccountLockoutPolicy {
    private static final Duration[] RESTRICTIONS = {
            Duration.ofMinutes(1), Duration.ofMinutes(2), Duration.ofMinutes(4),
            Duration.ofMinutes(8), Duration.ofMinutes(12), Duration.ofMinutes(15)
    };

    public Optional<Duration> restrictionForFailure(int consecutiveFailures) {
        if (consecutiveFailures < 5) {
            return Optional.empty();
        }
        int index = Math.min(consecutiveFailures - 5, RESTRICTIONS.length - 1);
        return Optional.of(RESTRICTIONS[index]);
    }
}
