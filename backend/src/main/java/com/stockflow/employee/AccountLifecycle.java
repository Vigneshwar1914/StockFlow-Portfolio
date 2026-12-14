package com.stockflow.employee;

import com.stockflow.auth.RefreshTokenSecrets;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import static com.stockflow.employee.AccountActions.Purpose.*;

@Service
class AccountLifecycle {
    private final AccountActions actions;
    private final RefreshTokenSecrets secrets;
    private final PasswordHashingService passwords;

    AccountLifecycle(AccountActions actions, RefreshTokenSecrets secrets, PasswordHashingService passwords) {
        this.actions = actions;
        this.secrets = secrets;
        this.passwords = passwords;
    }
    void requestActivation(String email) { actions.issue(email, ACTIVATION); }
    void requestActivationForEmployee(String email) { actions.issue(email, ACTIVATION); }
    void requestReset(String email) { actions.issue(email, RESET); }
    void activate(String token, String password) { actions.consume(hash(token), ACTIVATION, passwords.encode(password)); }
    void reset(String token, String password) { actions.consume(hash(token), RESET, passwords.encode(password)); }
    void change(Jwt principal, String current, String password) { actions.change(principal, current, passwords.encode(password)); }

    private byte[] hash(String token) {
        try { return secrets.hash(token); }
        catch (IllegalArgumentException malformed) { throw AccountActions.invalid(); }
    }
}
