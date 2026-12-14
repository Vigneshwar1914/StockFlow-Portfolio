package com.stockflow.platform.security;

import com.stockflow.auth.RefreshCookieFactory;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import java.time.Duration;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class BrowserSecurityPolicyTest {
    @Test void corsAllowsOnlyConfiguredCredentialedOrigin() {
        var configuration=new SecurityConfiguration("false",List.of("https://app.stockflow.test"));
        HttpServletRequest request=new MockHttpServletRequest();
        var cors=configuration.corsConfigurationSource().getCorsConfiguration(request);
        assertThat(cors.getAllowedOrigins()).containsExactly("https://app.stockflow.test");
        assertThat(cors.getAllowCredentials()).isTrue();
        assertThatThrownBy(()->new SecurityConfiguration("false",List.of("*"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void refreshCookieIsHostOnlyHttpOnlyScopedAndClearsWithMatchingAttributes() {
        var cookies=new RefreshCookieFactory("stockflow_refresh","Strict","/api/auth",true);
        var issued=cookies.issue("opaque",Duration.ofHours(8));
        var cleared=cookies.clear();
        assertThat(issued.toString()).contains("HttpOnly","Secure","Path=/api/auth","SameSite=Strict").doesNotContain("Domain=");
        assertThat(cleared.toString()).contains("Max-Age=0","HttpOnly","Secure","Path=/api/auth").doesNotContain("Domain=");
    }
}
