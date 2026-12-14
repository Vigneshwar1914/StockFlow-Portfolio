package com.stockflow.auth;

public enum SessionRevocationReason {
    ACCOUNT_DEACTIVATED,
    PASSWORD_CHANGED,
    PASSWORD_RESET,
    AUTHORIZATION_CHANGED,
    ADMIN,
    REFRESH_REUSE,
    USER_LOGOUT
}
