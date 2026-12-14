package com.stockflow.supplier;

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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.ByteBuffer;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers=TestDatabaseGuard.class)
class SupplierAuditRollbackIT {
    @Autowired SupplierCatalogueService suppliers;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean BusinessAuditService businessAudit;

    @Test void approvalAndEffectiveStatusRollBackWhenMandatoryBusinessAuditFails() {
        var fixture=new TransactionTemplate(transactions).execute(status -> {
            Jwt maker=principal("PROCUREMENT_MANAGER"), reviewer=principal("SUPER_ADMIN");
            var draft=suppliers.create(maker,new SupplierCatalogueService.SupplierInput("Audit Rollback Supplier",null,"OTHER","UNREGISTERED",null,null,null,null,null,null,null));
            suppliers.addContact(maker,draft.id(),new SupplierCatalogueService.ContactInput("Primary",null,"audit@example.test",null,true));
            suppliers.addAddress(maker,draft.id(),new SupplierCatalogueService.AddressInput("REGISTERED","1 Audit Road",null,"Pune","Maharashtra","411001",true));
            var ready=suppliers.get(maker,draft.id());
            var submitted=suppliers.submit(maker,draft.id(),ready.version());
            return new Fixture(maker,reviewer,draft.id(),submitted.version());
        });

        doThrow(new DataAccessResourceFailureException("audit unavailable"))
                .when(businessAudit).recordSupplierChange(any(),anyString(),any(),eq("APPROVAL_APPROVED"),any(),any(),any());
        try {
            assertThatThrownBy(() -> suppliers.decide(fixture.reviewer(),fixture.supplierId(),fixture.submittedVersion(),"APPROVED","Approve supplier"))
                    .isInstanceOf(DataAccessResourceFailureException.class);

            assertThat(jdbc.queryForObject("SELECT lifecycle_status FROM suppliers WHERE id=?",String.class,bytes(fixture.supplierId())))
                    .isEqualTo("PENDING_APPROVAL");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM supplier_approval_history WHERE supplier_id=? AND decision='APPROVED'",Integer.class,bytes(fixture.supplierId())))
                    .isZero();
        } finally { cleanup(fixture); }
    }

    private Jwt principal(String role) {
        UUID id=UUID.randomUUID();String suffix=id.toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",bytes(id),"A-"+suffix,id+"@stockflow.test","Audit rollback");
        UUID warehouse=null;
        if(role.equals("SUPER_ADMIN")) jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",bytes(UUID.randomUUID()),bytes(id));
        else {
            warehouse=UUID.randomUUID();UUID assignment=UUID.randomUUID();
            jdbc.update("INSERT INTO warehouses(id,warehouse_code,name) VALUES(?,?,?)",bytes(warehouse),"AW-"+suffix,"Audit warehouse");
            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",bytes(assignment),bytes(id),bytes(warehouse));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,?,?,?)",bytes(UUID.randomUUID()),bytes(id),role,bytes(assignment),bytes(warehouse));
            jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,?,?)",bytes(UUID.randomUUID()),bytes(id),role,bytes(id));
        }
        UUID session=UUID.randomUUID();
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,CURRENT_TIMESTAMP(6))",bytes(session),bytes(id));
        return Jwt.withTokenValue("supplier-audit-test").header("alg","RS256").subject(id.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();
    }

    private void cleanup(Fixture f) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            UUID maker=UUID.fromString(f.maker().getSubject()), reviewer=UUID.fromString(f.reviewer().getSubject());
            byte[] warehouse=jdbc.queryForObject("SELECT warehouse_id FROM employee_warehouse_assignments WHERE employee_id=? LIMIT 1",byte[].class,bytes(maker));
            jdbc.update("DELETE FROM supplier_approval_history WHERE supplier_id=?",bytes(f.supplierId()));
            jdbc.update("DELETE FROM supplier_contacts WHERE supplier_id=?",bytes(f.supplierId()));
            jdbc.update("DELETE FROM supplier_addresses WHERE supplier_id=?",bytes(f.supplierId()));
            jdbc.update("DELETE FROM suppliers WHERE id=?",bytes(f.supplierId()));
            jdbc.update("DELETE FROM employee_global_grants WHERE employee_id=?",bytes(maker));
            jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id IN (?,?)",bytes(maker),bytes(reviewer));
            jdbc.update("DELETE FROM employee_warehouse_assignments WHERE employee_id=?",bytes(maker));
            jdbc.update("DELETE FROM authentication_sessions WHERE employee_id IN (?,?)",bytes(maker),bytes(reviewer));
            jdbc.update("DELETE FROM warehouses WHERE id=?",warehouse);
            jdbc.update("DELETE FROM employees WHERE id IN (?,?)",bytes(maker),bytes(reviewer));
        });
    }

    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    private record Fixture(Jwt maker,Jwt reviewer,UUID supplierId,long submittedVersion) { }
}
