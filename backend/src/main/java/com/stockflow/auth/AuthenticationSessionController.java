package com.stockflow.auth;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/auth")
@ConditionalOnProperty(prefix = "stockflow.auth.jwt", name = "enabled", havingValue = "true")
class AuthenticationSessionController {
    private final AuthenticationSessionService sessions;
    private final RefreshCookieFactory cookies;

    AuthenticationSessionController(AuthenticationSessionService sessions, RefreshCookieFactory cookies) {
        this.sessions = sessions;
        this.cookies = cookies;
    }

    @GetMapping("/sessions")
    ResponseEntity<List<AuthenticationSessionService.SessionSummary>> list(@AuthenticationPrincipal Jwt principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(sessions.listOwnSessions(principal));
    }

    @DeleteMapping("/sessions/{sessionId}")
    ResponseEntity<Void> revoke(@AuthenticationPrincipal Jwt principal, @PathVariable UUID sessionId) {
        sessions.revokeOwnSession(principal, sessionId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@AuthenticationPrincipal Jwt principal) {
        sessions.logoutCurrent(principal);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore())
                .header("Set-Cookie", cookies.clear().toString()).build();
    }

    @PostMapping("/logout-all")
    ResponseEntity<Void> logoutAll(@AuthenticationPrincipal Jwt principal) {
        sessions.logoutAll(principal);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore())
                .header("Set-Cookie", cookies.clear().toString()).build();
    }
}
