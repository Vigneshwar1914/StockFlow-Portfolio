package com.stockflow.employee;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.CreationTimestamp;
import com.fasterxml.jackson.annotation.JsonIgnoreType;

import java.time.Instant;
import java.util.UUID;

/** Authentication-only credential state; never expose this persistence type from a web contract. */
@Entity
@Table(name = "employee_credentials")
@JsonIgnoreType
public class EmployeeCredential {
    static final String ARGON2ID_PREFIX = "$argon2id$v=19$m=19456,t=2,p=1$";

    @Id
    @Column(name = "employee_id", nullable = false, updatable = false, columnDefinition = "BINARY(16)")
    private UUID employeeId;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @MapsId
    @JoinColumn(name = "employee_id", nullable = false, updatable = false)
    private Employee employee;

    @Column(name = "password_hash", nullable = false, length = 255,
            columnDefinition = "VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin")
    private String passwordHash;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected EmployeeCredential() { }

    static EmployeeCredential create(Employee employee, String encodedPassword) {
        if (employee == null || employee.getLifecycleStatus() != EmployeeLifecycleStatus.ACTIVE) {
            throw new IllegalStateException("Credentials can only be assigned to active employees.");
        }
        if (encodedPassword == null || !encodedPassword.startsWith(ARGON2ID_PREFIX)) {
            throw new IllegalArgumentException("An Argon2id password hash is required.");
        }
        EmployeeCredential credential = new EmployeeCredential();
        credential.employee = employee;
        credential.passwordHash = encodedPassword;
        return credential;
    }

}
