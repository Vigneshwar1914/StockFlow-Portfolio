package com.stockflow.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "employee_login_throttles")
public class EmployeeLoginThrottle {
    @Id
    @Column(name = "employee_id", nullable = false, updatable = false, columnDefinition = "BINARY(16)")
    private UUID employeeId;
    @Column(name = "failed_attempts", nullable = false)
    private byte failedAttempts;
    @Column(name = "locked_until")
    private Instant lockedUntil;
    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    protected EmployeeLoginThrottle() { }
}
