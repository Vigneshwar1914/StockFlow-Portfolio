package com.stockflow.auth;

import com.stockflow.employee.PasswordHashingService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import jakarta.servlet.http.HttpServletRequest;

import java.util.Locale;

/** Authentication orchestration shared by the HTTP adapter and session persistence. */
@Service
@ConditionalOnProperty(prefix = "stockflow.auth.jwt", name = "enabled", havingValue = "true")
public class EmployeeAuthenticationService {
    private final IpLoginRateLimiter ipLimiter;
    private final EmployeeLoginLookup employees;
    private final LoginThrottleService throttles;
    private final PasswordHashingService passwords;
    private final DummyPasswordHash dummyHash;
    private final AuthenticationSessionService sessions;
    private final JwtKeyConfiguration.AccessTokenIssuer accessTokens;
    private final RecruiterAccessPolicy recruiterAccess;

    public EmployeeAuthenticationService(IpLoginRateLimiter ipLimiter, EmployeeLoginLookup employees,
            LoginThrottleService throttles, PasswordHashingService passwords, DummyPasswordHash dummyHash,
            AuthenticationSessionService sessions, JwtKeyConfiguration.AccessTokenIssuer accessTokens,
            RecruiterAccessPolicy recruiterAccess) {
        this.ipLimiter = ipLimiter;
        this.employees = employees;
        this.throttles = throttles;
        this.passwords = passwords;
        this.dummyHash = dummyHash;
        this.sessions = sessions;
        this.accessTokens = accessTokens;
        this.recruiterAccess = recruiterAccess;
    }

    public IssuedAuthentication authenticate(String email, String rawPassword, HttpServletRequest request) {
        ipLimiter.checkAndCount(request);
        if (email == null || rawPassword == null) {
            dummyHash.matches(rawPassword, passwords);
            throw new InvalidAuthenticationException();
        }
        String normalizedEmail = email.strip().toLowerCase(Locale.ROOT);
        EmployeeLoginLookup.LoginCandidate employee = employees.findByNormalizedEmail(normalizedEmail);
        boolean recruiter = employee != null && recruiterAccess.isConfiguredRecruiter(employee.employeeId());
        if (recruiter && !recruiterAccess.accessPermitted(employee.employeeId())) {
            dummyHash.matches(rawPassword, passwords);
            throw new InvalidAuthenticationException();
        }
        if (employee == null || !employee.eligible()) {
            dummyHash.matches(rawPassword, passwords);
            throw new InvalidAuthenticationException();
        }

        if (!recruiter && throttles.remainingRestriction(employee.employeeId()).isPresent()) {
            dummyHash.matches(rawPassword, passwords);
            throw new InvalidAuthenticationException();
        }
        if (!passwords.matches(rawPassword, employee.passwordHash())) {
            if (!recruiter) throttles.recordFailure(employee.employeeId());
            throw new InvalidAuthenticationException();
        }
        if (!recruiter && !throttles.clearAfterSuccessfulLogin(employee.employeeId())) {
            throw new InvalidAuthenticationException();
        }

        AuthenticationSessionService.SessionGrant session = sessions.create(employee.employeeId(), employee.authorizationVersion());
        String accessToken = accessTokens.issue(session.employeeId(), session.sessionId(), session.authorizationVersion());
        return new IssuedAuthentication(accessToken, session.refreshToken(), session.sessionId());
    }

    public static final class IssuedAuthentication {
        private final String accessToken;
        private final String refreshToken;
        private final java.util.UUID sessionId;

        IssuedAuthentication(String accessToken, String refreshToken, java.util.UUID sessionId) {
            this.accessToken = accessToken;
            this.refreshToken = refreshToken;
            this.sessionId = sessionId;
        }
        public String accessToken() { return accessToken; }
        public String refreshToken() { return refreshToken; }
        public java.util.UUID sessionId() { return sessionId; }
        @Override public String toString() { return "IssuedAuthentication[accessToken=redacted, refreshToken=redacted]"; }
    }
}
