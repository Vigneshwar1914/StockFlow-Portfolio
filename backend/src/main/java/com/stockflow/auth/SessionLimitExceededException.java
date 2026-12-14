package com.stockflow.auth;

public final class SessionLimitExceededException extends RuntimeException {
    private final int maximumActiveSessions;

    public SessionLimitExceededException(int maximumActiveSessions) {
        super("The maximum number of concurrent sessions has been reached.");
        this.maximumActiveSessions = maximumActiveSessions;
    }

    public int maximumActiveSessions() { return maximumActiveSessions; }
}
