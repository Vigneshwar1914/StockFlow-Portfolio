package com.stockflow.platform.errors;

import com.stockflow.auth.InvalidAuthenticationException;
import com.stockflow.auth.IpLoginRateLimitException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

class AuthenticationErrorResponseTest {
    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    @Test
    void authenticationFailureIsGenericAndNotCacheable() {
        var response = handler.invalidAuthentication();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(response.getHeaders().getFirst(HttpHeaders.PRAGMA)).isEqualTo("no-cache");
        assertThat(response.getBody().getDetail()).isEqualTo("Authentication failed.");
    }

    @Test
    void ipRateLimitReturnsRetryAfterAndGenericNonCacheableProblem() {
        var response = handler.loginRateLimited(new IpLoginRateLimitException(17));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("17");
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(response.getBody().getDetail()).isEqualTo("Login request rate limit exceeded.");
    }
}
