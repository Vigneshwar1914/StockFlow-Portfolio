package com.stockflow.auth;

import com.stockflow.platform.audit.SecurityAuditService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

@RestController
@RequestMapping("/api/auth")
@ConditionalOnProperty(prefix = "stockflow.auth.jwt", name = "enabled", havingValue = "true")
class AuthenticationApiController {
    private static final Duration REFRESH_LIFETIME = Duration.ofHours(8);
    private static final long ACCESS_LIFETIME_SECONDS = 600;

    private final EmployeeAuthenticationService authentication;
    private final RefreshAuthenticationService refresh;
    private final RefreshCookieFactory cookies;
    private final SecurityAuditService audit;

    AuthenticationApiController(EmployeeAuthenticationService authentication, RefreshAuthenticationService refresh,
                                RefreshCookieFactory cookies, SecurityAuditService audit) {
        this.authentication = authentication;
        this.refresh = refresh;
        this.cookies = cookies;
        this.audit = audit;
    }

    @PostMapping("/login")
    ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest input, HttpServletRequest request) {
        EmployeeAuthenticationService.IssuedAuthentication issued;
        try {
            issued = authentication.authenticate(input.email(), input.password(), request);
        } catch (InvalidAuthenticationException failure) {
            audit.recordFailure(SecurityAuditService.Event.LOGIN_FAILURE, null, null, null);
            throw failure;
        } catch (IpLoginRateLimitException limited) {
            audit.recordFailure(SecurityAuditService.Event.LOGIN_FAILURE, null, null, null);
            throw limited;
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Pragma", "no-cache")
                .header("Set-Cookie", cookies.issue(issued.refreshToken(), REFRESH_LIFETIME).toString())
                .body(new TokenResponse(issued.accessToken(), "Bearer", ACCESS_LIFETIME_SECONDS));
    }

    @PostMapping("/refresh")
    ResponseEntity<?> refresh(HttpServletRequest request) {
        String presented = cookies.read(request);
        try {
            var result = refresh.refresh(presented);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Pragma", "no-cache")
                    .header("Set-Cookie", cookies.issue(result.refreshToken(), REFRESH_LIFETIME).toString())
                    .body(new TokenResponse(result.accessToken(), "Bearer", ACCESS_LIFETIME_SECONDS));
        } catch (InvalidAuthenticationException failure) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "Authentication failed.");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .cacheControl(CacheControl.noStore()).header("Pragma", "no-cache")
                    .header("Set-Cookie", cookies.clear().toString()).body(problem);
        }
    }

    record LoginRequest(@NotBlank @Email @Size(max = 254) String email,
                        @jakarta.validation.constraints.NotNull @Size(max = 256) String password) {
        @Override public String toString() { return "LoginRequest[redacted]"; }
    }

    record TokenResponse(String accessToken, String tokenType, long expiresIn) {
        @Override public String toString() { return "TokenResponse[accessToken=redacted]"; }
    }
}
