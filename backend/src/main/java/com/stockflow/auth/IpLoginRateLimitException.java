package com.stockflow.auth;

public final class IpLoginRateLimitException extends RuntimeException {
    private final long retryAfterSeconds;

    public IpLoginRateLimitException(long retryAfterSeconds) {
        super("Login request rate limit exceeded.");
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long retryAfterSeconds() { return retryAfterSeconds; }
}
