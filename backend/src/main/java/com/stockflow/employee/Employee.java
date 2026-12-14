package com.stockflow.employee;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;

import java.time.Instant;
import java.util.UUID;

/** Employee identity and lifecycle state; password and session data belong to authentication. */
@Entity
@Table(name = "employees")
public class Employee {
    @Id
    @UuidGenerator
    @Column(name = "id", nullable = false, updatable = false, columnDefinition = "BINARY(16)")
    private UUID id;

    @NotBlank
    @Column(name = "employee_code", nullable = false, length = 32, updatable = false)
    private String employeeCode;

    @NotBlank
    @Email
    @Column(name = "email", nullable = false, length = 254)
    private String email;

    @NotBlank
    @Column(name = "first_name", nullable = false, length = 100)
    private String firstName;

    @Column(name = "last_name", length = 100)
    private String lastName;

    @Column(name = "phone", length = 32)
    private String phone;

    @Column(name = "designation", length = 100)
    private String designation;

    @Enumerated(EnumType.STRING)
    @Column(name = "lifecycle_status", nullable = false, length = 24)
    private EmployeeLifecycleStatus lifecycleStatus;

    @Column(name = "account_locked", nullable = false)
    private boolean accountLocked;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "authorization_version", nullable = false)
    private long authorizationVersion;

    protected Employee() { }

    public Employee(String employeeCode, String email, String firstName) {
        this.employeeCode = employeeCode;
        this.email = email;
        this.firstName = firstName;
        this.lifecycleStatus = EmployeeLifecycleStatus.PENDING_ACTIVATION;
    }

    @PrePersist
    private void canonicalize() {
        employeeCode = EmployeeCanonicalizer.employeeCode(employeeCode);
        email = EmployeeCanonicalizer.email(email);
    }

    void updateProfile(String firstName, String lastName, String phone, String designation) {
        this.firstName = firstName;
        this.lastName = lastName;
        this.phone = phone;
        this.designation = designation;
    }

    void changeVerifiedEmail(String email) { this.email = EmployeeCanonicalizer.email(email); }

    void changeLifecycle(EmployeeLifecycleStatus status) { lifecycleStatus = status; }
    void setAdministrativeLock(boolean locked) { accountLocked = locked; }
    void advanceAuthorizationVersion() { authorizationVersion++; }

    public UUID getId() { return id; }
    public String getEmployeeCode() { return employeeCode; }
    public String getEmail() { return email; }
    public String getFirstName() { return firstName; }
    public String getLastName() { return lastName; }
    public String getPhone() { return phone; }
    public String getDesignation() { return designation; }
    public EmployeeLifecycleStatus getLifecycleStatus() { return lifecycleStatus; }
    public boolean isAccountLocked() { return accountLocked; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getVersion() { return version; }
    public long getAuthorizationVersion() { return authorizationVersion; }
}
