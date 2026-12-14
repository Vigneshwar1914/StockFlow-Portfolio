package com.stockflow.employee;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;
import java.util.UUID;

interface EmployeeCredentialRepository extends JpaRepository<EmployeeCredential, UUID> {
    @Query("select c.passwordHash from EmployeeCredential c join c.employee e "
            + "where e.id = :employeeId and e.lifecycleStatus = :active and e.accountLocked = false")
    Optional<String> findUsableHash(UUID employeeId, EmployeeLifecycleStatus active);
}
