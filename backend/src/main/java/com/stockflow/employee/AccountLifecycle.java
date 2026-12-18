package com.stockflow.employee;

import com.stockflow.auth.RefreshTokenSecrets;
import com.stockflow.auth.RecruiterAccessPolicy;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import static com.stockflow.employee.AccountActions.Purpose.*;

@Service
class AccountLifecycle {
    private final AccountActions actions;
    private final RefreshTokenSecrets secrets;
    private final PasswordHashingService passwords;
    private final RecruiterAccessPolicy recruiterAccess;

    AccountLifecycle(AccountActions actions, RefreshTokenSecrets secrets, PasswordHashingService passwords,
                     RecruiterAccessPolicy recruiterAccess) {
        this.actions = actions;
        this.secrets = secrets;
        this.passwords = passwords;
        this.recruiterAccess = recruiterAccess;
    }
    void requestActivation(String email) { actions.issue(email, ACTIVATION); }
    void requestActivationForEmployee(String email) { actions.issue(email, ACTIVATION); }
    void requestReset(String email) { actions.issue(email, RESET); }
    void activate(String token, String password) { actions.consume(hash(token), ACTIVATION, passwords.encode(password)); }
    void reset(String token, String password) { actions.consume(hash(token), RESET, passwords.encode(password)); }
    void change(Jwt principal, String current, String password) {
        if (principal != null && recruiterAccess.isConfiguredRecruiter(parseEmployeeId(principal))) {
            throw new org.springframework.security.access.AccessDeniedException("This account action is unavailable.");
        }
        actions.change(principal, current, passwords.encode(password));
    }

    private static java.util.UUID parseEmployeeId(Jwt principal) {
        try { return java.util.UUID.fromString(principal.getSubject()); }
        catch (RuntimeException malformed) { return null; }
    }

    private byte[] hash(String token) {
        try { return secrets.hash(token); }
        catch (IllegalArgumentException malformed) { throw AccountActions.invalid(); }
    }
}
