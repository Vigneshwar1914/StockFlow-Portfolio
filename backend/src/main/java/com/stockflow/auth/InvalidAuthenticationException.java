package com.stockflow.auth;

public final class InvalidAuthenticationException extends RuntimeException {
    public InvalidAuthenticationException() {
        super("Authentication failed.");
    }
}
