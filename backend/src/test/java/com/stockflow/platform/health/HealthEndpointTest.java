package com.stockflow.platform.health;

import com.stockflow.platform.security.SecurityConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.authentication.logout.LogoutFilter;
import org.springframework.security.web.csrf.CsrfFilter;

import static org.assertj.core.api.Assertions.assertThat;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = HealthController.class, properties = "stockflow.auth.jwt.enabled=false")
@Import(SecurityConfiguration.class)
@ImportAutoConfiguration({SecurityAutoConfiguration.class, ServletWebSecurityAutoConfiguration.class,
        SecurityFilterAutoConfiguration.class})
class HealthEndpointTest {
    @Autowired MockMvc mvc;
    @Autowired FilterChainProxy security;

    @Test void healthIsPublicAndContainsNoOperationalDetails() throws Exception {
        mvc.perform(get("/health")).andExpect(status().isOk()).andExpect(content().json("{\"status\":\"UP\"}"));
    }

    @Test void unknownBusinessRoutesAreDenied() throws Exception {
        mvc.perform(get("/api/private")).andExpect(status().isUnauthorized());
    }

    @Test void cookieAuthenticationSecurityAndResponseHeadersArePresent() throws Exception {
        mvc.perform(get("/health").secure(true))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().exists("X-Content-Type-Options"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("X-Frame-Options","DENY"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().exists("Strict-Transport-Security"));
        assertThat(security.getFilters("/api/private")).anyMatch(CsrfFilter.class::isInstance);
    }

    @Test void frameworkLogoutDoesNotBypassTheDefaultDenyPolicy() {
        assertThat(security.getFilters("/logout")).noneMatch(LogoutFilter.class::isInstance);
    }
}
