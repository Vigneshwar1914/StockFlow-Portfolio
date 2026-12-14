package com.stockflow.supplier;

import com.stockflow.auth.AuthenticationSessionService;
import com.stockflow.platform.audit.BusinessAuditService;
import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.ByteBuffer;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class SupplierApprovalRevocationConcurrencyIT {
    @Autowired SupplierCatalogueService suppliers;
    @Autowired AuthenticationSessionService sessions;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean BusinessAuditService audit;

    @Test void approvalThatLocksAuthorizationFirstCommitsBeforeConcurrentSessionRevocation() throws Exception {
        Fixture f = fixture("Approval wins authorization ordering");
        var inAudit = new CountDownLatch(1);
        var finishApproval = new CountDownLatch(1);
        var start = new CyclicBarrier(3);
        doAnswer(invocation -> {
            inAudit.countDown();
            if (!finishApproval.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Approval release timed out.");
            return null;
        }).when(audit).recordSupplierChange(any(), anyString(), eq(f.supplierId()), eq("APPROVAL_APPROVED"), any(), any(), any());

        try (var pool = Executors.newFixedThreadPool(2)) {
            var approved = pool.submit(() -> {
                await(start);
                return new TransactionTemplate(transactions).execute(status ->
                        suppliers.decide(f.reviewer(), f.supplierId(), f.submittedVersion(), "APPROVED", "Concurrent approval"));
            });
            var revoked = pool.submit(() -> {
                await(start);
                await(inAudit);
                new TransactionTemplate(transactions).executeWithoutResult(status -> sessions.revokeOwnSession(f.reviewer(), sessionId(f.reviewer())));
            });
            await(start);
            assertThat(inAudit.await(10, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> jdbc.queryForObject("SELECT id FROM employees WHERE id=? FOR UPDATE NOWAIT",byte[].class,bytes(employeeId(f.reviewer()))))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            finishApproval.countDown();
            assertThat(approved.get(15, TimeUnit.SECONDS).lifecycleStatus()).isEqualTo("ACTIVE");
            revoked.get(15, TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT lifecycle_status FROM suppliers WHERE id=?", String.class, bytes(f.supplierId()))).isEqualTo("ACTIVE");
            assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM authentication_sessions WHERE id=?", Boolean.class, bytes(sessionId(f.reviewer())))).isTrue();
        } finally {
            finishApproval.countDown();
            cleanup(f);
        }
    }

    @Test void sessionRevokedBeforeApprovalAuthorizationCheckCannotApproveSupplier() throws Exception {
        Fixture f = fixture("Revocation wins authorization ordering");
        var revokedButUncommitted = new CountDownLatch(1);
        var commitRevocation = new CountDownLatch(1);
        var start = new CyclicBarrier(3);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var revoked = pool.submit(() -> {
                await(start);
                new TransactionTemplate(transactions).executeWithoutResult(status -> {
                    jdbc.queryForObject("SELECT id FROM employees WHERE id=? FOR UPDATE", byte[].class, bytes(employeeId(f.reviewer())));
                    sessions.revokeOwnSession(f.reviewer(), sessionId(f.reviewer()));
                    revokedButUncommitted.countDown();
                    await(commitRevocation);
                });
            });
            var approval = pool.submit(() -> {
                await(start);
                if (!revokedButUncommitted.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Revocation did not acquire authorization first.");
                try {
                    new TransactionTemplate(transactions).execute(status -> suppliers.decide(f.reviewer(), f.supplierId(), f.submittedVersion(), "APPROVED", "Must be denied after revocation"));
                    return false;
                } catch (AccessDeniedException denied) { return true; }
            });
            await(start);
            assertThat(revokedButUncommitted.await(10, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> jdbc.queryForObject("SELECT id FROM employees WHERE id=? FOR UPDATE NOWAIT",byte[].class,bytes(employeeId(f.reviewer()))))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            commitRevocation.countDown();
            revoked.get(15, TimeUnit.SECONDS);
            assertThat(approval.get(15, TimeUnit.SECONDS)).isTrue();
            assertThat(jdbc.queryForObject("SELECT lifecycle_status FROM suppliers WHERE id=?", String.class, bytes(f.supplierId()))).isEqualTo("PENDING_APPROVAL");
        } finally {
            commitRevocation.countDown();
            cleanup(f);
        }
    }

    private Fixture fixture(String legalName) {
        Jwt maker = principal(false), reviewer = principal(true);
        return new TransactionTemplate(transactions).execute(status -> {
            var draft = suppliers.create(maker, new SupplierCatalogueService.SupplierInput(legalName, null, "OTHER", "UNREGISTERED", null, null, "IMMEDIATE", null, null, null, null));
            suppliers.addContact(maker, draft.id(), new SupplierCatalogueService.ContactInput("Primary", null, "primary@approval.test", null, true));
            suppliers.addAddress(maker, draft.id(), new SupplierCatalogueService.AddressInput("REGISTERED", "1 Approval Road", null, "Pune", "Maharashtra", "411001", true));
            var ready = suppliers.get(maker, draft.id());
            var submitted = suppliers.submit(maker, draft.id(), ready.version());
            return new Fixture(draft.id(), submitted.version(), maker, reviewer);
        });
    }

    private Jwt principal(boolean superAdmin) {
        UUID id = UUID.randomUUID(); String suffix = id.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')", bytes(id), "R-" + suffix, id + "@stockflow.test", "Approval Race");
        if (superAdmin) jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')", bytes(UUID.randomUUID()), bytes(id));
        else {
            UUID warehouse = UUID.randomUUID(), assignment = UUID.randomUUID();
            jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)", bytes(warehouse), "RW-" + suffix, "Review warehouse");
            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)", bytes(assignment), bytes(id), bytes(warehouse));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,?,?,?)", bytes(UUID.randomUUID()), bytes(id), "PROCUREMENT_MANAGER", bytes(assignment), bytes(warehouse));
            jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,?,?)", bytes(UUID.randomUUID()), bytes(id), "PROCUREMENT_MANAGER", bytes(id));
        }
        UUID session = UUID.randomUUID();
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,CURRENT_TIMESTAMP(6))", bytes(session), bytes(id));
        return Jwt.withTokenValue("supplier-approval-race").header("alg", "RS256").subject(id.toString()).claim("sid", session.toString()).claim("authorization_version", 0L).build();
    }

    private void cleanup(Fixture f) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            UUID maker = employeeId(f.maker()), reviewer = employeeId(f.reviewer());
            jdbc.update("DELETE FROM business_audit_events WHERE resource_type='SUPPLIER' AND resource_id=?", bytes(f.supplierId()));
            jdbc.update("DELETE FROM supplier_approval_history WHERE supplier_id=?", bytes(f.supplierId()));
            jdbc.update("DELETE FROM supplier_contacts WHERE supplier_id=?", bytes(f.supplierId()));
            jdbc.update("DELETE FROM supplier_addresses WHERE supplier_id=?", bytes(f.supplierId()));
            jdbc.update("DELETE FROM suppliers WHERE id=?", bytes(f.supplierId()));
            jdbc.update("DELETE FROM employee_global_grants WHERE employee_id=?", bytes(maker));
            jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id IN (?,?)", bytes(maker), bytes(reviewer));
            byte[] warehouse = jdbc.queryForObject("SELECT warehouse_id FROM employee_warehouse_assignments WHERE employee_id=?", byte[].class, bytes(maker));
            jdbc.update("DELETE FROM employee_warehouse_assignments WHERE employee_id=?", bytes(maker));
            jdbc.update("DELETE FROM authentication_sessions WHERE employee_id IN (?,?)", bytes(maker), bytes(reviewer));
            jdbc.update("DELETE FROM warehouses WHERE id=?", warehouse);
            jdbc.update("DELETE FROM employees WHERE id IN (?,?)", bytes(maker), bytes(reviewer));
        });
    }

    private static void await(CountDownLatch latch) {
        try { if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Concurrency latch timed out."); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
    }

    private static void await(CyclicBarrier barrier) {
        try { barrier.await(10, TimeUnit.SECONDS); }
        catch (Exception failure) { throw new IllegalStateException("Concurrent authorization operation did not reach its start barrier.", failure); }
    }
    private static UUID sessionId(Jwt jwt) { return UUID.fromString(jwt.getClaimAsString("sid")); }
    private static UUID employeeId(Jwt jwt) { return UUID.fromString(jwt.getSubject()); }
    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    private record Fixture(UUID supplierId, long submittedVersion, Jwt maker, Jwt reviewer) { }
}
