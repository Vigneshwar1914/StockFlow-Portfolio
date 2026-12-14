package com.stockflow.auth;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.stereotype.Component;

/** Generates bearer secrets and derives non-reversible database lookup hashes. */
@Component
public final class RefreshTokenSecrets {
    private static final int TOKEN_BYTES = 32;
    private final SecureRandom random;

    public RefreshTokenSecrets() {
        this(new SecureRandom());
    }

    RefreshTokenSecrets(SecureRandom random) {
        this.random = random;
    }

    public String generate() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public byte[] hash(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) {
            throw new IllegalArgumentException("Refresh token is required.");
        }
        try {
            return MessageDigest.getInstance("SHA-256").digest(Base64.getUrlDecoder().decode(token));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }
}
