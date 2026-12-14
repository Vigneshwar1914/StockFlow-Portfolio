package com.stockflow.auth;

import org.springframework.stereotype.Service;

import java.util.UUID;
import com.stockflow.platform.audit.SecurityAuditService;

@Service
public class RefreshTokenRotationService {
    private final AuthenticationSessionStore store;
    private final RefreshTokenSecrets secrets;
    private final SecurityAuditService audit;

    public RefreshTokenRotationService(AuthenticationSessionStore store, RefreshTokenSecrets secrets,
                                       SecurityAuditService audit) {
        this.store = store;
        this.secrets = secrets;
        this.audit = audit;
    }

    public RotatedRefreshToken rotate(String presentedToken) {
        final byte[] oldHash;
        try {
            oldHash = secrets.hash(presentedToken);
        } catch (IllegalArgumentException exception) {
            audit.recordFailure(SecurityAuditService.Event.REFRESH_FAILURE, null, null, null);
            throw new InvalidAuthenticationException();
        }
        UUID replacementId = UUID.randomUUID();
        String replacement = secrets.generate();
        AuthenticationSessionStore.RefreshRotation result = store.rotate(oldHash, replacementId, secrets.hash(replacement));
        if (result.outcome() != AuthenticationSessionStore.RefreshRotation.Outcome.ROTATED) {
            throw new InvalidAuthenticationException();
        }
        return new RotatedRefreshToken(result.sessionId(), result.employeeId(), result.authorizationVersion(), replacement);
    }

    public static final class RotatedRefreshToken {
        private final UUID sessionId;
        private final UUID employeeId;
        private final long authorizationVersion;
        private final String rawToken;

        RotatedRefreshToken(UUID sessionId, UUID employeeId, long authorizationVersion, String rawToken) {
            this.sessionId = sessionId;
            this.employeeId = employeeId;
            this.authorizationVersion = authorizationVersion;
            this.rawToken = rawToken;
        }

        public UUID sessionId() { return sessionId; }
        public UUID employeeId() { return employeeId; }
        public long authorizationVersion() { return authorizationVersion; }
        public String rawToken() { return rawToken; }

        @Override public String toString() { return "RotatedRefreshToken[redacted]"; }
    }
}
