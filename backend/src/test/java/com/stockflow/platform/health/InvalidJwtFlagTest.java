package com.stockflow.platform.health;

import com.stockflow.platform.security.SecurityConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class InvalidJwtFlagTest {
    @Test
    void rejectsAnInvalidJwtFlagBeforeStartingWithoutTheDefaultDenyChain() {
        new WebApplicationContextRunner()
                .withUserConfiguration(SecurityConfiguration.class)
                .withPropertyValues("stockflow.auth.jwt.enabled=invalid")
                .run(context -> assertThat(context.getStartupFailure())
                        .hasRootCauseMessage("stockflow.auth.jwt.enabled must be true or false."));
    }
}
