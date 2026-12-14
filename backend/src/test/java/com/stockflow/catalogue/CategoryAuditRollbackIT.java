package com.stockflow.catalogue;

import com.stockflow.platform.audit.BusinessAuditService;
import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.nio.ByteBuffer;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class CategoryAuditRollbackIT {
    @Autowired CategoryCatalogueService categories;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean BusinessAuditService businessAudit;

    @Test
    void categoryWriteRollsBackWhenBusinessAuditCannotBeRecorded() {
        UUID employee = UUID.randomUUID();
        String suffix = employee.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id, employee_code, email, first_name, lifecycle_status) VALUES (?,?,?,?,'ACTIVE')",
                bytes(employee), "SF-" + suffix, employee + "@stockflow.test", "Audit rollback");
        UUID session = UUID.randomUUID();
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES (?,?,'SUPER_ADMIN')",
                bytes(UUID.randomUUID()), bytes(employee));
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at) VALUES (?,?,0,CURRENT_TIMESTAMP(6) + INTERVAL 8 HOUR)",
                bytes(session), bytes(employee));
        Jwt admin = Jwt.withTokenValue("test-principal").header("alg", "RS256").subject(employee.toString())
                .claim("sid", session.toString()).claim("authorization_version", 0L).build();
        int before = jdbc.queryForObject("SELECT COUNT(*) FROM categories", Integer.class);
        doThrow(new DataAccessResourceFailureException("audit unavailable"))
                .when(businessAudit).recordCategoryChange(any(), anyString(), any(), any(), any(), any(), any());

        assertThatThrownBy(() -> categories.create(admin,
                new CategoryCatalogueService.CreateCategory("AUDIT-FAIL-" + suffix, "Must roll back " + suffix, null, null)))
                .isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories", Integer.class)).isEqualTo(before);
    }

    private static byte[] bytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }
}
