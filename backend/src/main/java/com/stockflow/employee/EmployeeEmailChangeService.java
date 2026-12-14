package com.stockflow.employee;

import com.stockflow.auth.AuthenticationSessionService;
import com.stockflow.auth.RefreshTokenSecrets;
import com.stockflow.auth.SessionRevocationReason;
import com.stockflow.platform.audit.SecurityAuditService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static com.stockflow.employee.EmployeeAccessStore.bytes;

@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class EmployeeEmailChangeService {
    private final JdbcTemplate jdbc;
    private final EmployeeRepository employees;
    private final EmployeeAccessStore access;
    private final PasswordCredentialService credentials;
    private final AuthenticationSessionService sessions;
    private final RefreshTokenSecrets tokens;
    private final AccountMail mail;
    private final Clock clock;
    private final SecurityAuditService audit;

    EmployeeEmailChangeService(JdbcTemplate jdbc, EmployeeRepository employees, EmployeeAccessStore access,
            PasswordCredentialService credentials,
            AuthenticationSessionService sessions, RefreshTokenSecrets tokens, AccountMail mail, Clock clock,
            SecurityAuditService audit) {
        this.jdbc=jdbc; this.employees=employees; this.access=access; this.credentials=credentials;
        this.sessions=sessions; this.tokens=tokens; this.mail=mail; this.clock=clock;
        this.audit=audit;
    }

    public void request(Jwt principal, UUID targetId, String proposed, String currentPassword) {
        UUID actor; UUID session; Long version;
        try { actor=UUID.fromString(principal.getSubject()); session=UUID.fromString(principal.getClaimAsString("sid")); version=principal.getClaim("authorization_version"); }
        catch(RuntimeException invalid) { throw denied(); }
        if(actor.equals(targetId)) throw denied();
        employees.findForCredentialWrite(actor).orElseThrow(EmployeeEmailChangeService::denied);
        if(targetId==null || version==null || !sessions.isCurrentForUpdate(session,actor,version) || !access.isSuperAdmin(actor)
                || !sessions.isRecentlyAuthenticated(session,actor,version,Duration.ofMinutes(5))
                || !credentials.matchesForActiveUnlockedEmployee(actor,currentPassword)) throw denied();
        var target=employees.findForCredentialWrite(targetId).orElseThrow(EmployeeEmailChangeService::invalid);
        if(target.getLifecycleStatus()!=EmployeeLifecycleStatus.ACTIVE || target.isAccountLocked()) throw invalid();
        if(proposed==null || proposed.isBlank() || proposed.length()>512) throw invalid();
        String email=EmployeeCanonicalizer.email(proposed);
        if(email.length()>254 || !email.matches("[^ @]+@[^ @]+[.][^ @]+") || email.equals(target.getEmail())) throw invalid();
        if(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM employees WHERE email=? AND id<>?)",Boolean.class,email,bytes(targetId))) throw invalid();
        Instant now=clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        Timestamp since=Timestamp.from(now.minus(Duration.ofHours(1)));
        Integer recent=jdbc.queryForObject("SELECT COUNT(*) FROM employee_email_change_requests WHERE employee_id=? AND created_at>?",Integer.class,bytes(targetId),since);
        Timestamp last=jdbc.query("SELECT MAX(created_at) FROM employee_email_change_requests WHERE employee_id=?",rs->rs.next()?rs.getTimestamp(1):null,bytes(targetId));
        if(recent!=null && recent>=3) return;
        if(last!=null && now.isBefore(last.toInstant().plusSeconds(60))) return;
        jdbc.update("UPDATE employee_email_change_requests SET token_hash=NULL,invalidated_at=? WHERE employee_id=? AND token_hash IS NOT NULL AND consumed_at IS NULL",Timestamp.from(now),bytes(targetId));
        String raw=tokens.generate();
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO employee_email_change_requests(id,employee_id,initiated_by,original_email,proposed_email,token_hash,created_at,expires_at) VALUES(?,?,?,?,?,?,?,?)",
                bytes(id),bytes(targetId),bytes(actor),target.getEmail(),email,tokens.hash(raw),Timestamp.from(now),Timestamp.from(now.plus(Duration.ofHours(24))));
        audit.record(SecurityAuditService.Event.EMAIL_CHANGE_REQUESTED, SecurityAuditService.Outcome.SUCCEEDED,
                actor, targetId, session);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCommit(){mail.sendEmailChange(email,raw);}
        });
    }

    public void verify(String raw) {
        byte[] hash; try { hash=tokens.hash(raw); } catch(IllegalArgumentException bad){throw invalid();}
        byte[] targetBytes=jdbc.query("SELECT employee_id FROM employee_email_change_requests WHERE token_hash=? AND consumed_at IS NULL AND invalidated_at IS NULL AND expires_at>?",
                rs->rs.next()?rs.getBytes(1):null,hash,Timestamp.from(clock.instant()));
        if(targetBytes==null) throw invalid();
        var target=employees.findForCredentialWrite(EmployeeAccessStore.uuid(targetBytes)).orElseThrow(EmployeeEmailChangeService::invalid);
        var request=jdbc.query("SELECT id,original_email,proposed_email,initiated_by FROM employee_email_change_requests WHERE employee_id=? AND token_hash=? AND consumed_at IS NULL AND invalidated_at IS NULL AND expires_at>? FOR UPDATE",
                rs->rs.next()?new Request(rs.getBytes(1),rs.getString(2),rs.getString(3),EmployeeAccessStore.uuid(rs.getBytes(4))):null,targetBytes,hash,Timestamp.from(clock.instant()));
        if(request==null) throw invalid();
        if(target.getLifecycleStatus()!=EmployeeLifecycleStatus.ACTIVE || target.isAccountLocked() || !target.getEmail().equals(request.original)) throw invalid();
        if(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM employees WHERE email=? AND id<>?)",Boolean.class,request.proposed,targetBytes)) throw invalid();
        int consumed=jdbc.update("UPDATE employee_email_change_requests SET consumed_at=?,token_hash=NULL WHERE id=? AND token_hash=? AND consumed_at IS NULL AND invalidated_at IS NULL AND expires_at>?",
                Timestamp.from(clock.instant()),request.id,hash,Timestamp.from(clock.instant()));
        if(consumed!=1) throw invalid();
        target.changeVerifiedEmail(request.proposed);
        target.advanceAuthorizationVersion();
        employees.flush();
        sessions.revokeAllForEmployee(target.getId(),SessionRevocationReason.AUTHORIZATION_CHANGED);
        audit.record(SecurityAuditService.Event.EMAIL_CHANGED, SecurityAuditService.Outcome.SUCCEEDED,
                request.initiator, target.getId(), null);
        String old=request.original;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCommit(){mail.notifyEmailChanged(old);}
        });
    }
    private static AccessDeniedException denied(){return new AccessDeniedException("Email change is forbidden.");}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("Email verification is invalid or expired.");}
    private record Request(byte[] id,String original,String proposed,UUID initiator){}
}
