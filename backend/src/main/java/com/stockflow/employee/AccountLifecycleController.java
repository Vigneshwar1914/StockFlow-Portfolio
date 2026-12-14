package com.stockflow.employee;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import com.stockflow.platform.audit.SecurityAuditService;
import org.springframework.web.bind.annotation.*;

import static com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY;

@RestController
@RequestMapping("/api/auth")
class AccountLifecycleController {
    private final AccountLifecycle accounts;
    private final com.stockflow.auth.ReauthenticationService reauthentication;
    private final com.stockflow.auth.IpLoginRateLimiter ipLimiter;
    private final SecurityAuditService audit;
    AccountLifecycleController(AccountLifecycle accounts, com.stockflow.auth.ReauthenticationService reauthentication,
                               com.stockflow.auth.IpLoginRateLimiter ipLimiter, SecurityAuditService audit) { this.accounts = accounts; this.reauthentication=reauthentication; this.ipLimiter=ipLimiter; this.audit=audit; }

    @PostMapping("/reauthenticate")
    ResponseEntity<Void> reauthenticate(@AuthenticationPrincipal Jwt principal, @Valid @RequestBody PasswordProof input,
            jakarta.servlet.http.HttpServletRequest request) {
        try {
            reauthentication.reauthenticate(principal,input.currentPassword(),request);
        } catch (com.stockflow.auth.InvalidAuthenticationException failure) {
            recordReauthenticationFailure(principal);
            throw failure;
        } catch (com.stockflow.auth.IpLoginRateLimitException limited) {
            recordReauthenticationFailure(principal);
            throw limited;
        }
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/activation/requests")
    ResponseEntity<Void> requestActivation(@Valid @RequestBody Address input, jakarta.servlet.http.HttpServletRequest request) {
        ipLimiter.checkAndCount(request);
        accounts.requestActivation(input.email());
        return accepted();
    }

    @PostMapping({"/password-reset/requests", "/forgot-password"})
    ResponseEntity<Void> requestReset(@Valid @RequestBody Address input, jakarta.servlet.http.HttpServletRequest request) {
        ipLimiter.checkAndCount(request);
        accounts.requestReset(input.email());
        return accepted();
    }

    @PostMapping("/activation")
    ResponseEntity<Void> activate(@Valid @RequestBody Redeem input, jakarta.servlet.http.HttpServletRequest request) {
        ipLimiter.checkAndCount(request);
        accounts.activate(input.token(), input.newPassword());
        return completed();
    }

    @PostMapping("/password-reset")
    ResponseEntity<Void> reset(@Valid @RequestBody Redeem input, jakarta.servlet.http.HttpServletRequest request) {
        ipLimiter.checkAndCount(request);
        accounts.reset(input.token(), input.newPassword());
        return completed();
    }

    @PostMapping("/password-change")
    ResponseEntity<Void> change(@AuthenticationPrincipal Jwt principal, @Valid @RequestBody Change input) {
        accounts.change(principal, input.currentPassword(), input.newPassword());
        return completed();
    }

    private static ResponseEntity<Void> accepted() { return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).build(); }
    private static ResponseEntity<Void> completed() { return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build(); }
    private void recordReauthenticationFailure(Jwt principal) {
        java.util.UUID employee = null;
        java.util.UUID session = null;
        try { employee = java.util.UUID.fromString(principal.getSubject()); } catch (RuntimeException ignored) { }
        try { session = java.util.UUID.fromString(principal.getClaimAsString("sid")); } catch (RuntimeException ignored) { }
        audit.recordFailure(SecurityAuditService.Event.REAUTH_FAILURE, employee, employee, session);
    }

    record Address(@NotBlank @Email @Size(max=254) String email) { @Override public String toString() { return "Address[redacted]"; } }
    record PasswordProof(@NotNull @Size(max=256) @JsonProperty(access=WRITE_ONLY) String currentPassword) { @Override public String toString(){return "PasswordProof[redacted]";} }
    record Redeem(@NotBlank @Size(max=128) @JsonProperty(access = WRITE_ONLY) String token,
                  @NotNull @Size(max=256) @JsonProperty(access = WRITE_ONLY) String newPassword) {
        @Override public String toString() { return "Redeem[redacted]"; }
    }
    record Change(@NotNull @Size(max=256) @JsonProperty(access = WRITE_ONLY) String currentPassword,
                  @NotNull @Size(max=256) @JsonProperty(access = WRITE_ONLY) String newPassword) {
        @Override public String toString() { return "Change[redacted]"; }
    }
}
