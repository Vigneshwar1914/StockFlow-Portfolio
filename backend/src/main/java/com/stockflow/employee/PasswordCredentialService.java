package com.stockflow.employee;

import org.springframework.stereotype.Service;

import java.util.UUID;

/** Credential matching and safe initial credential storage for employee account workflows. */
@Service
public final class PasswordCredentialService {
    private final PasswordHashingService hashing;
    private final EmployeeCredentialWriter writer;

    public PasswordCredentialService(PasswordHashingService hashing, EmployeeCredentialWriter writer) {
        this.hashing = hashing;
        this.writer = writer;
    }

    public void initializeActiveEmployee(UUID employeeId, String rawPassword) {
        String encodedPassword = hashing.encode(rawPassword);
        writer.storeInitialCredential(employeeId, encodedPassword);
    }

    public boolean matchesForActiveUnlockedEmployee(UUID employeeId, String rawPassword) {
        if (employeeId == null || rawPassword == null) {
            return false;
        }
        String encodedPassword = writer.usableHash(employeeId);
        return encodedPassword != null && hashing.matches(rawPassword, encodedPassword);
    }
}
