package com.stockflow.auth;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IpLoginRateLimiterTest {
    @Test
    void hashesCanonicalSocketAddressesWithoutAcceptingHostnames() {
        assertThat(IpLoginRateLimiter.hashAddress("127.0.0.1"))
                .containsExactly(IpLoginRateLimiter.hashAddress("127.0.0.1"));
        assertThatThrownBy(() -> IpLoginRateLimiter.hashAddress("localhost"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A numeric socket peer address is required.");
    }
}
