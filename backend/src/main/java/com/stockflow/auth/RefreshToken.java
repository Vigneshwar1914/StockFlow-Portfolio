package com.stockflow.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "refresh_tokens")
public class RefreshToken {
    @Id
    @Column(name = "id", nullable = false, updatable = false, columnDefinition = "BINARY(16)")
    private UUID id;
    @Column(name = "session_id", nullable = false, updatable = false, columnDefinition = "BINARY(16)")
    private UUID sessionId;
    @Column(name = "token_hash", nullable = false, updatable = false, columnDefinition = "BINARY(32)")
    private byte[] tokenHash;
    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;
    @Column(name = "consumed_at")
    private Instant consumedAt;
    @Column(name = "replaced_by", columnDefinition = "BINARY(16)")
    private UUID replacedBy;
    protected RefreshToken() { }
}
