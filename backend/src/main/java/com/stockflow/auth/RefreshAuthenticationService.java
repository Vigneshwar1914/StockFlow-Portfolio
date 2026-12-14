package com.stockflow.auth;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(prefix = "stockflow.auth.jwt", name = "enabled", havingValue = "true")
public class RefreshAuthenticationService {
    private final RefreshTokenRotationService rotation;
    private final JwtKeyConfiguration.AccessTokenIssuer accessTokens;

    public RefreshAuthenticationService(RefreshTokenRotationService rotation,
            JwtKeyConfiguration.AccessTokenIssuer accessTokens) {
        this.rotation = rotation;
        this.accessTokens = accessTokens;
    }

    public RefreshedAuthentication refresh(String presentedRefreshToken) {
        var rotated = rotation.rotate(presentedRefreshToken);
        String accessToken = accessTokens.issue(rotated.employeeId(), rotated.sessionId(), rotated.authorizationVersion());
        return new RefreshedAuthentication(accessToken, rotated.rawToken(), rotated.sessionId());
    }

    public static final class RefreshedAuthentication {
        private final String accessToken;
        private final String refreshToken;
        private final java.util.UUID sessionId;
        RefreshedAuthentication(String accessToken, String refreshToken, java.util.UUID sessionId) {
            this.accessToken = accessToken;
            this.refreshToken = refreshToken;
            this.sessionId = sessionId;
        }
        public String accessToken() { return accessToken; }
        public String refreshToken() { return refreshToken; }
        public java.util.UUID sessionId() { return sessionId; }
        @Override public String toString() { return "RefreshedAuthentication[accessToken=redacted, refreshToken=redacted]"; }
    }
}
