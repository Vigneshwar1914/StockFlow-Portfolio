package com.stockflow.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "authentication_sessions")
public class AuthenticationSession {
    @Id
    @Column(name = "id", nullable = false, updatable = false, columnDefinition = "BINARY(16)")
    private UUID id;
    @Column(name = "employee_id", nullable = false, updatable = false, columnDefinition = "BINARY(16)")
    private UUID employeeId;
    @Column(name = "authorization_version", nullable = false, updatable = false)
    private long authorizationVersion;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "last_reauthenticated_at")
    private Instant lastReauthenticatedAt;
    @Column(name = "last_activity_at", nullable = false)
    private Instant lastActivityAt;
    @Column(name = "absolute_expires_at", nullable = false, updatable = false)
    private Instant absoluteExpiresAt;
    @Column(name = "revoked_at")
    private Instant revokedAt;
    @Column(name = "revoke_reason", length = 32)
    private String revokeReason;
    @Version
    @Column(name = "version", nullable = false)
    private Long version;
    protected AuthenticationSession() { }
}
