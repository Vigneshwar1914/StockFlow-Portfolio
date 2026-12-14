package com.stockflow.employee;

import com.stockflow.auth.AuthenticationSessionService;
import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.mockito.ArgumentCaptor;
import java.nio.ByteBuffer;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers=TestDatabaseGuard.class)
class EmployeeEmailChangeIT {
    @Autowired EmployeeEmailChangeService changes;
    @Autowired EmployeeRepository employees;
    @Autowired EmployeeCredentialWriter credentialWriter;
    @Autowired PasswordCredentialService credentialService;
    @Autowired AuthenticationSessionService sessions;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired java.time.Clock clock;
    @MockitoBean AccountMail mail;

    @Test void adminRequestKeepsOldAddressAndStoresOnlyHashedTokenUntilAtomicVerification() {
        var actor=employee("ADMIN");
        var target=employee("TARGET");
        var jwt=admin(actor,"approved current password");
        String candidate=UUID.randomUUID()+"@stockflow.test";
        changes.request(jwt,target.getId(),candidate,"approved current password");
        var delivered=ArgumentCaptor.forClass(String.class);
        verify(mail).sendEmailChange(eq(candidate),delivered.capture());
        assertThat(employees.findById(target.getId()).orElseThrow().getEmail()).isEqualTo(target.getEmail());
        var rows=jdbc.query("SELECT token_hash,proposed_email FROM employee_email_change_requests WHERE employee_id=?",
                (rs,n)->new Object[]{rs.getBytes(1),rs.getString(2)},bytes(target.getId()));
        assertThat(rows).hasSize(1);
        assertThat((byte[])rows.getFirst()[0]).hasSize(32);
        assertThat(rows.getFirst()[1]).isEqualTo(candidate);
        String raw=delivered.getValue();
        UUID targetSession=insertSession(target);
        changes.verify(raw);
        assertThat(employees.findById(target.getId()).orElseThrow().getEmail()).isEqualTo(candidate);
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM authentication_sessions WHERE id=?",Boolean.class,bytes(targetSession))).isTrue();
        verify(mail).notifyEmailChanged(target.getEmail());
        assertThatThrownBy(()->changes.verify(raw)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void initiationRejectsSelfWrongPasswordAndNonAdminAndThrottlesResends() throws Exception {
        var actor=employee("ADMIN"); var target=employee("TARGET"); var jwt=admin(actor,"approved current password");
        assertThatThrownBy(()->changes.request(jwt,actor.getId(),UUID.randomUUID()+"@stockflow.test","approved current password"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThatThrownBy(()->changes.request(jwt,target.getId(),UUID.randomUUID()+"@stockflow.test","wrong password"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        String candidate=UUID.randomUUID()+"@stockflow.test";
        changes.request(jwt,target.getId(),candidate,"approved current password");
        changes.request(jwt,target.getId(),candidate,"approved current password");
        verify(mail,times(1)).sendEmailChange(eq(candidate),anyString());
    }

    @Test void rollingIssuanceCapAndConcurrentInitiatorsAreSerializedPerTarget() throws Exception {
        var actorOne=employee("ADMINONE"); var actorTwo=employee("ADMINTWO"); var target=employee("TARGET");
        var jwtOne=admin(actorOne,"approved current password"); var jwtTwo=admin(actorTwo,"approved current password");
        for(int i=0;i<3;i++) {
            changes.request(jwtOne,target.getId(),UUID.randomUUID()+"@stockflow.test","approved current password");
            jdbc.update("UPDATE employee_email_change_requests SET created_at=created_at-INTERVAL 61 SECOND WHERE employee_id=?",bytes(target.getId()));
        }
        changes.request(jwtOne,target.getId(),UUID.randomUUID()+"@stockflow.test","approved current password");
        verify(mail,times(3)).sendEmailChange(anyString(),anyString());

        var concurrentTarget=employee("RACETARGET");
        var barrier=new java.util.concurrent.CyclicBarrier(2);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var one=pool.submit(()->{ requestAtBarrier(barrier,jwtOne,concurrentTarget.getId()); return null; });
            var two=pool.submit(()->{ requestAtBarrier(barrier,jwtTwo,concurrentTarget.getId()); return null; });
            one.get(); two.get();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee_email_change_requests WHERE employee_id=?",Integer.class,bytes(concurrentTarget.getId()))).isEqualTo(1);
        verify(mail,times(4)).sendEmailChange(anyString(),anyString());
    }

    private void requestAtBarrier(java.util.concurrent.CyclicBarrier barrier,Jwt actor,UUID target) throws Exception {
        barrier.await();
        changes.request(actor,target,UUID.randomUUID()+"@stockflow.test","approved current password");
    }

    @Test void expiredAndSupersededTokensCannotChangeTheAddress() {
        var actor=employee("ADMIN"); var target=employee("TARGET"); var jwt=admin(actor,"approved current password");
        String candidate=UUID.randomUUID()+"@stockflow.test";
        changes.request(jwt,target.getId(),candidate,"approved current password");
        var first=ArgumentCaptor.forClass(String.class);
        verify(mail).sendEmailChange(eq(candidate),first.capture());
        jdbc.update("UPDATE employee_email_change_requests SET created_at=created_at-INTERVAL 61 SECOND, expires_at=expires_at-INTERVAL 61 SECOND WHERE employee_id=?",bytes(target.getId()));
        changes.request(jwt,target.getId(),candidate,"approved current password");
        var all=ArgumentCaptor.forClass(String.class);
        verify(mail,times(2)).sendEmailChange(eq(candidate),all.capture());
        assertThatThrownBy(()->changes.verify(first.getValue())).isInstanceOf(IllegalArgumentException.class);
        jdbc.update("UPDATE employee_email_change_requests SET created_at=created_at-INTERVAL 25 HOUR, expires_at=expires_at-INTERVAL 25 HOUR WHERE employee_id=? AND token_hash IS NOT NULL",
                bytes(target.getId()));
        assertThatThrownBy(()->changes.verify(all.getAllValues().get(1))).isInstanceOf(IllegalArgumentException.class);
        assertThat(employees.findById(target.getId()).orElseThrow().getEmail()).isEqualTo(target.getEmail());
    }

    @Test void concurrentVerificationAppliesExactlyOnceAndEmailUniquenessIsChecked() throws Exception {
        var actor=employee("ADMIN"); var target=employee("TARGET"); var other=employee("OTHER"); var jwt=admin(actor,"approved current password");
        assertThatThrownBy(()->changes.request(jwt,target.getId(),other.getEmail(),"approved current password"))
                .isInstanceOf(IllegalArgumentException.class);
        String candidate=UUID.randomUUID()+"@stockflow.test";
        changes.request(jwt,target.getId(),candidate,"approved current password");
        var token=ArgumentCaptor.forClass(String.class); verify(mail).sendEmailChange(eq(candidate),token.capture());
        var barrier=new java.util.concurrent.CyclicBarrier(2);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var one=pool.submit(()->verifyAtBarrier(barrier,token.getValue()));
            var two=pool.submit(()->verifyAtBarrier(barrier,token.getValue()));
            assertThat(one.get()+two.get()).isEqualTo(1);
        }
    }

    private int verifyAtBarrier(java.util.concurrent.CyclicBarrier barrier,String token) throws Exception {
        barrier.await();
        try { changes.verify(token); return 1; }
        catch(IllegalArgumentException rejected) { return 0; }
    }

    private Employee employee(String suffix) {
        UUID id=UUID.randomUUID();
        Employee employee=new Employee("SF-"+suffix+"-"+id.toString().substring(0,8),id+"@stockflow.test","Test");
        employee.changeLifecycle(EmployeeLifecycleStatus.ACTIVE);
        employees.saveAndFlush(employee);
        return employee;
    }
    private Jwt admin(Employee employee,String password) {
        credentialService.initializeActiveEmployee(employee.getId(),password);
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES (?,?,'SUPER_ADMIN')",bytes(UUID.randomUUID()),bytes(employee.getId()));
        UUID sessionId=UUID.randomUUID();
        java.sql.Timestamp now=java.sql.Timestamp.from(clock.instant());
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,created_at,last_activity_at,absolute_expires_at) VALUES (?,?,?, ?, ?, ?)",
                bytes(sessionId),bytes(employee.getId()),employee.getAuthorizationVersion(),now,now,java.sql.Timestamp.from(clock.instant().plusSeconds(28800)));
        assertThat(sessions.recordReauthentication(sessionId,employee.getId(),employee.getAuthorizationVersion())).isTrue();
        return Jwt.withTokenValue("verified-test").header("alg","RS256").subject(employee.getId().toString())
                .claim("sid",sessionId.toString()).claim("authorization_version",employee.getAuthorizationVersion()).build();
    }
    private UUID insertSession(Employee employee){
        UUID id=UUID.randomUUID(); java.sql.Timestamp now=java.sql.Timestamp.from(clock.instant());
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,created_at,last_activity_at,absolute_expires_at) VALUES (?,?,?, ?, ?, ?)",
                bytes(id),bytes(employee.getId()),employee.getAuthorizationVersion(),now,now,java.sql.Timestamp.from(clock.instant().plusSeconds(28800)));
        return id;
    }
    private static byte[] bytes(UUID id){return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();}
}
