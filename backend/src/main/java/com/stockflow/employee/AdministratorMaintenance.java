package com.stockflow.employee;

import com.stockflow.auth.SessionRevocationReason;
import jakarta.validation.Validator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import com.stockflow.platform.audit.SecurityAuditService;

import java.util.UUID;

@Service
public class AdministratorMaintenance {
    private final TransactionTemplate transaction;
    private final EmployeeAccessStore access;
    private final EmployeeRepository employees;
    private final EmployeeCredentialWriter credentials;
    private final PasswordHashingService passwords;
    private final AccountActions actions;
    private final JdbcClient jdbc;
    private final Validator validator;
    private final SecurityAuditService audit;

    AdministratorMaintenance(PlatformTransactionManager manager, EmployeeAccessStore access, EmployeeRepository employees,
                             EmployeeCredentialWriter credentials, PasswordHashingService passwords, AccountActions actions,
                             JdbcClient jdbc, Validator validator, SecurityAuditService audit) {
        this.transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.access = access;
        this.employees = employees;
        this.credentials = credentials;
        this.passwords = passwords;
        this.actions = actions;
        this.jdbc = jdbc;
        this.validator = validator;
        this.audit = audit;
    }

    public void bootstrap(String code, String email, String firstName, String password) {
        var input = new EmployeeManagementService.CreateEmployee(EmployeeCanonicalizer.employeeCode(code),
                EmployeeCanonicalizer.email(email), firstName, null, null, null);
        if (!validator.validate(input).isEmpty()) throw new IllegalArgumentException("Invalid administrator identity.");
        String encoded = passwords.encode(password);
        transaction.executeWithoutResult(status -> {
            access.lockAdministration();
            if (jdbc.sql("UPDATE administrator_bootstrap SET completed=TRUE WHERE singleton_id=1 AND completed=FALSE")
                    .update() != 1) throw new IllegalStateException("Bootstrap is closed.");
            Employee employee = new Employee(input.employeeCode(), input.email(), firstName.strip());
            employee.changeLifecycle(EmployeeLifecycleStatus.ACTIVE);
            employees.saveAndFlush(employee);
            credentials.storeInitialCredential(employee.getId(), encoded);
            access.grantRole(employee.getId(), EmployeeAccessStore.Role.SUPER_ADMIN, null, null, employee.getId());
            audit.record(SecurityAuditService.Event.ADMIN_BOOTSTRAP, SecurityAuditService.Outcome.SUCCEEDED,
                    employee.getId(), employee.getId(), null);
        });
    }

    public void recover(UUID id, String password) {
        String encoded = passwords.encode(password);
        transaction.executeWithoutResult(status -> {
            access.lockAdministration();
            Employee employee = employees.findForCredentialWrite(id).orElseThrow(AccountActions::invalid);
            if (employee.getLifecycleStatus() != EmployeeLifecycleStatus.ACTIVE || !employee.isAccountLocked()
                    || !access.isSuperAdmin(id)) {
                throw AccountActions.invalid();
            }
            employee.setAdministrativeLock(false);
            actions.replacePassword(employee, encoded, SessionRevocationReason.PASSWORD_RESET);
            audit.record(SecurityAuditService.Event.ADMIN_RECOVERY, SecurityAuditService.Outcome.SUCCEEDED,
                    null, employee.getId(), null);
        });
    }
}
