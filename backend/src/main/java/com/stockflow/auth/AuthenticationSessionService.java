package com.stockflow.auth;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class AuthenticationSessionService {
    private final AuthenticationSessionStore store;
    private final RefreshTokenSecrets secrets;

    public AuthenticationSessionService(AuthenticationSessionStore store, RefreshTokenSecrets secrets) {
        this.store = store;
        this.secrets = secrets;
    }

    SessionGrant create(UUID employeeId, long authorizationVersion) {
        UUID sessionId = UUID.randomUUID();
        UUID tokenId = UUID.randomUUID();
        String token = secrets.generate();
        store.create(sessionId, employeeId, authorizationVersion, tokenId, secrets.hash(token));
        return new SessionGrant(sessionId, employeeId, authorizationVersion, token);
    }

    public boolean isCurrent(UUID sessionId, UUID employeeId, long authorizationVersion) {
        return store.isCurrent(sessionId, employeeId, authorizationVersion);
    }

    public boolean recordReauthentication(UUID sessionId, UUID employeeId, long authorizationVersion) {
        return store.recordReauthentication(sessionId, employeeId, authorizationVersion);
    }

    public boolean isRecentlyAuthenticated(UUID sessionId, UUID employeeId, long authorizationVersion,
                                           java.time.Duration maximumAge) {
        return store.isRecentlyAuthenticated(sessionId, employeeId, authorizationVersion, maximumAge);
    }

    /** Rechecks the session inside the caller's transaction after the employee row is locked. */
    public boolean isCurrentForUpdate(UUID sessionId, UUID employeeId, long authorizationVersion) {
        return store.isCurrentForUpdate(sessionId, employeeId, authorizationVersion);
    }

    /** Accepts the verified resource-server principal. Never pass an unverified token or request fields here. */
    public List<SessionSummary> listOwnSessions(Jwt verifiedPrincipal) {
        return store.listOwnSessions(SessionActor.from(verifiedPrincipal));
    }

    public void logoutCurrent(Jwt verifiedPrincipal) {
        var actor = SessionActor.from(verifiedPrincipal);
        store.revokeOwnSessions(actor, actor.sessionId());
    }

    public void revokeOwnSession(Jwt verifiedPrincipal, UUID targetSessionId) {
        store.revokeOwnSessions(SessionActor.from(verifiedPrincipal), Objects.requireNonNull(targetSessionId));
    }

    public void logoutAll(Jwt verifiedPrincipal) {
        store.revokeOwnSessions(SessionActor.from(verifiedPrincipal), null);
    }

    /** Call only after qualifying business activity, never from polling, authentication, or refresh. */
    public boolean recordBusinessActivity(Jwt verifiedPrincipal) {
        var actor = SessionActor.from(verifiedPrincipal);
        return store.recordBusinessActivity(actor.sessionId(), actor.employeeId(), actor.authorizationVersion());
    }

    /** Participates in the caller's lifecycle, credential, or authorization transaction. */
    public int revokeAllForEmployee(UUID employeeId, SessionRevocationReason reason) {
        return store.revokeAllForEmployee(employeeId, reason);
    }

    public int purgeExpiredBatch() {
        return store.purgeExpiredBatch();
    }

    public record SessionSummary(UUID sessionId, Instant createdAt, Instant lastActivityAt,
                                 Instant absoluteExpiresAt, boolean currentSession) { }

    record SessionActor(UUID sessionId, UUID employeeId, long authorizationVersion) {
        static SessionActor from(Jwt principal) {
            return new SessionActor(UUID.fromString(principal.getClaimAsString("sid")),
                    UUID.fromString(principal.getSubject()), principal.<Long>getClaim("authorization_version"));
        }
    }

    record SessionGrant(UUID sessionId, UUID employeeId, long authorizationVersion, String refreshToken) {
        @Override public String toString() { return "SessionGrant[sessionId=" + sessionId + ", refreshToken=redacted]"; }
    }
}
