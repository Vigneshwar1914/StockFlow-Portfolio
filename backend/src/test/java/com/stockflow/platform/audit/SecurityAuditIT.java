package com.stockflow.platform.audit;

import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class SecurityAuditIT {
    @Autowired SecurityAuditService audit;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    @Test void failuresAreDurableAndSuccessfulEventsJoinTheBusinessTransaction() {
        int beforeFailure = count(SecurityAuditService.Event.LOGIN_FAILURE);
        audit.recordFailure(SecurityAuditService.Event.LOGIN_FAILURE, null, null, null);
        assertThat(count(SecurityAuditService.Event.LOGIN_FAILURE)).isEqualTo(beforeFailure + 1);

        int beforeSuccess = count(SecurityAuditService.Event.EMPLOYEE_PROFILE_CHANGED);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            audit.record(SecurityAuditService.Event.EMPLOYEE_PROFILE_CHANGED,
                    SecurityAuditService.Outcome.SUCCEEDED, null, null, null);
            status.setRollbackOnly();
        });
        assertThat(count(SecurityAuditService.Event.EMPLOYEE_PROFILE_CHANGED)).isEqualTo(beforeSuccess);
    }

    private int count(SecurityAuditService.Event event) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM security_audit_events WHERE event_type=?", Integer.class,
                event.name());
    }
}
