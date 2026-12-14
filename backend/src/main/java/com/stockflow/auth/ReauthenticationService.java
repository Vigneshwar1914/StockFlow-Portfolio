package com.stockflow.auth;

import com.stockflow.employee.PasswordCredentialService;
import com.stockflow.employee.PasswordHashingService;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class ReauthenticationService {
    private final IpLoginRateLimiter limiter;
    private final PasswordCredentialService credentials;
    private final AuthenticationSessionService sessions;
    private final LoginThrottleService throttles;
    private final DummyPasswordHash dummyHash;
    private final PasswordHashingService hashing;

    public ReauthenticationService(IpLoginRateLimiter limiter, PasswordCredentialService credentials,
                                   AuthenticationSessionService sessions, LoginThrottleService throttles,
                                   DummyPasswordHash dummyHash, PasswordHashingService hashing) {
        this.limiter = limiter;
        this.credentials = credentials;
        this.sessions = sessions;
        this.throttles=throttles;
        this.dummyHash=dummyHash;
        this.hashing=hashing;
    }

    public void reauthenticate(Jwt principal, String currentPassword, jakarta.servlet.http.HttpServletRequest request) {
        limiter.checkAndCount(request);
        UUID employee;
        UUID session;
        Long version;
        try {
            employee = UUID.fromString(principal.getSubject());
            session = UUID.fromString(principal.getClaimAsString("sid"));
            version = principal.getClaim("authorization_version");
        } catch (RuntimeException invalid) {
            throw new InvalidAuthenticationException();
        }
        if (version == null) throw new InvalidAuthenticationException();
        if (throttles.remainingRestriction(employee).isPresent()) {
            dummyHash.matches(currentPassword, hashing);
            throw new InvalidAuthenticationException();
        }
        if (!credentials.matchesForActiveUnlockedEmployee(employee, currentPassword)) {
            throttles.recordFailure(employee);
            throw new InvalidAuthenticationException();
        }
        if (!sessions.recordReauthentication(session, employee, version)) {
            throw new InvalidAuthenticationException();
        }
    }

}
