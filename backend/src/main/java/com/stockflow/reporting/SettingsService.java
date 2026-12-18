package com.stockflow.reporting;

import com.stockflow.employee.AuthorizationService;
import com.stockflow.auth.RecruiterAccessPolicy;
import com.stockflow.platform.audit.BusinessAuditService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.ByteBuffer;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

@Service
public class SettingsService {
    private static final UUID ORGANIZATION_RESOURCE=UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final JdbcTemplate jdbc;private final AuthorizationService auth;private final BusinessAuditService audit;private final Clock clock;
    private final RecruiterAccessPolicy recruiterAccess;
    public SettingsService(JdbcTemplate jdbc,AuthorizationService auth,BusinessAuditService audit,Clock clock,
                           RecruiterAccessPolicy recruiterAccess){this.jdbc=jdbc;this.auth=auth;this.audit=audit;this.clock=clock;this.recruiterAccess=recruiterAccess;}

    @Transactional
    public OrganizationSettings organization(Jwt p){auth.requireSuperAdminGlobal(p);return jdbc.query("SELECT organization_name,time_zone,version FROM organization_settings WHERE singleton_id=1",(r,n)->new OrganizationSettings(r.getString(1),r.getString(2),r.getLong(3))).stream().findFirst().orElse(new OrganizationSettings("StockFlow","UTC",0));}

    @Transactional
    public OrganizationSettings updateOrganization(Jwt p,OrganizationSettingsInput input){UUID actor=auth.requireSuperAdminGlobal(p);if(input==null||input.organizationName()==null||input.organizationName().isBlank()||input.organizationName().strip().length()>160||input.timeZone()==null||input.expectedVersion()<0||input.reason()!=null&&input.reason().length()>1000)throw bad("Organization name, time zone and version are required.");try{ZoneId.of(input.timeZone());}catch(RuntimeException invalid){throw bad("Time zone is invalid.");}
        var old=jdbc.query("SELECT organization_name,time_zone,version FROM organization_settings WHERE singleton_id=1 FOR UPDATE",(r,n)->new OrganizationSettings(r.getString(1),r.getString(2),r.getLong(3))).stream().findFirst().orElse(null);
        long version=old==null?0:old.version();if(version!=input.expectedVersion())throw new ResponseStatusException(HttpStatus.CONFLICT,"Organization settings changed; reload and retry.");Timestamp now=Timestamp.from(clock.instant());if(old==null){jdbc.update("INSERT INTO organization_settings(singleton_id,organization_name,time_zone,updated_by,updated_at,version) VALUES(1,?,?,?,?,1)",input.organizationName().strip(),input.timeZone(),bytes(actor),now);}else{int changed=jdbc.update("UPDATE organization_settings SET organization_name=?,time_zone=?,updated_by=?,updated_at=?,version=version+1 WHERE singleton_id=1 AND version=?",input.organizationName().strip(),input.timeZone(),bytes(actor),now,version);if(changed!=1)throw new ResponseStatusException(HttpStatus.CONFLICT,"Organization settings changed; reload and retry.");}
        audit.recordSettingsChange(actor,"SUPER_ADMIN:GLOBAL","ORGANIZATION_SETTINGS",ORGANIZATION_RESOURCE,old==null?null:Map.of("organizationName",old.organizationName(),"timeZone",old.timeZone()),Map.of("organizationName",input.organizationName().strip(),"timeZone",input.timeZone()),input.reason()==null?"Updated organization settings":input.reason().strip());return organization(p);}

    @Transactional(readOnly=true)
    public ProfilePreferences preferences(Jwt p){auth.requireActiveEmployee(p);UUID actor=actor(p);return jdbc.query("SELECT color_scheme,locale_code,version FROM employee_profile_preferences WHERE employee_id=?",(r,n)->new ProfilePreferences(r.getString(1),r.getString(2),r.getLong(3)),bytes(actor)).stream().findFirst().orElse(new ProfilePreferences("SYSTEM","en-IN",0));}

    @Transactional
    public ProfilePreferences updatePreferences(Jwt p,ProfilePreferencesInput input){auth.requireActiveEmployee(p);UUID actor=actor(p);if(recruiterAccess.isConfiguredRecruiter(actor))throw new org.springframework.security.access.AccessDeniedException("This account action is unavailable.");if(input==null||input.colorScheme()==null||!java.util.Set.of("SYSTEM","LIGHT","DARK").contains(input.colorScheme().toUpperCase(java.util.Locale.ROOT))||input.localeCode()==null||!java.util.Set.of("en-IN","en-US").contains(input.localeCode())||input.expectedVersion()<0)throw bad("Choose a supported color scheme, locale and version.");jdbc.queryForObject("SELECT id FROM employees WHERE id=? FOR UPDATE",byte[].class,bytes(actor));String scheme=input.colorScheme().toUpperCase(java.util.Locale.ROOT);var old=jdbc.query("SELECT color_scheme,locale_code,version FROM employee_profile_preferences WHERE employee_id=? FOR UPDATE",(r,n)->new ProfilePreferences(r.getString(1),r.getString(2),r.getLong(3)),bytes(actor)).stream().findFirst().orElse(null);long version=old==null?0:old.version();if(version!=input.expectedVersion())throw new ResponseStatusException(HttpStatus.CONFLICT,"Profile preferences changed; reload and retry.");Timestamp now=Timestamp.from(clock.instant());if(old==null)jdbc.update("INSERT INTO employee_profile_preferences(employee_id,color_scheme,locale_code,updated_at,version) VALUES(?,?,?,?,1)",bytes(actor),scheme,input.localeCode(),now);else jdbc.update("UPDATE employee_profile_preferences SET color_scheme=?,locale_code=?,updated_at=?,version=version+1 WHERE employee_id=? AND version=?",scheme,input.localeCode(),now,bytes(actor),version);
        audit.recordSettingsChange(actor,"EMPLOYEE:SELF","PROFILE_PREFERENCES",actor,old==null?null:Map.of("colorScheme",old.colorScheme(),"localeCode",old.localeCode()),Map.of("colorScheme",scheme,"localeCode",input.localeCode()),"Updated profile preferences");return preferences(p);}

    private static UUID actor(Jwt p){try{return UUID.fromString(p.getSubject());}catch(RuntimeException invalid){throw new org.springframework.security.access.AccessDeniedException("The requested action is not authorized.");}}
    private static byte[] bytes(UUID id){return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();}
    private static ResponseStatusException bad(String message){return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);}
    public record OrganizationSettings(String organizationName,String timeZone,long version){}public record OrganizationSettingsInput(String organizationName,String timeZone,long expectedVersion,String reason){}public record ProfilePreferences(String colorScheme,String localeCode,long version){}public record ProfilePreferencesInput(String colorScheme,String localeCode,long expectedVersion){}
}
