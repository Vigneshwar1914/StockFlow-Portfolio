package com.stockflow.employee;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
class EmployeeCredentialWriter {
    private final EmployeeRepository employees;
    private final EmployeeCredentialRepository credentials;

    EmployeeCredentialWriter(EmployeeRepository employees, EmployeeCredentialRepository credentials) {
        this.employees = employees;
        this.credentials = credentials;
    }

    @Transactional
    void storeInitialCredential(UUID employeeId, String encodedPassword) {
        Employee employee = employees.findForCredentialWrite(employeeId)
                .orElseThrow(() -> new IllegalArgumentException("Employee does not exist."));
        if (employee.getLifecycleStatus() != EmployeeLifecycleStatus.ACTIVE) {
            throw new IllegalStateException("Credentials can only be assigned to active employees.");
        }
        if (employee.isAccountLocked()) {
            throw new IllegalStateException("Credentials cannot be initialized for a locked employee.");
        }
        if (credentials.existsById(employeeId)) {
            throw new IllegalStateException("An employee credential already exists.");
        }
        credentials.saveAndFlush(EmployeeCredential.create(employee, encodedPassword));
    }

    @Transactional(readOnly = true)
    String usableHash(UUID employeeId) {
        return credentials.findUsableHash(employeeId, EmployeeLifecycleStatus.ACTIVE).orElse(null);
    }
}
