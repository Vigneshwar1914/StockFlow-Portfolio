package com.stockflow.warehouse;

import com.stockflow.employee.AuthorizationService;
import com.stockflow.auth.AuthenticationSessionService;
import com.stockflow.inventory.ProductWarehouseMappingService;
import com.stockflow.platform.audit.BusinessAuditService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.nio.ByteBuffer;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.*;

@Service
public class WarehouseService {
    static final List<String> TYPES = List.of("DISTRIBUTION_CENTER", "FULFILMENT_CENTER", "CROSS_DOCK",
            "COLD_STORAGE", "BULK_STORAGE", "RETAIL_BACKROOM", "OTHER");
    private final JdbcClient jdbc;
    private final AuthorizationService authorization;
    private final BusinessAuditService audit;
    private final Clock clock;
    private final JsonMapper json;
    private final AuthenticationSessionService sessions;
    private final ProductWarehouseMappingService warehouseMappings;

    WarehouseService(JdbcClient jdbc, AuthorizationService authorization, BusinessAuditService audit, Clock clock, JsonMapper json,
                     AuthenticationSessionService sessions, ProductWarehouseMappingService warehouseMappings) {
        this.jdbc=jdbc; this.authorization=authorization; this.audit=audit; this.clock=clock; this.json=json; this.sessions=sessions;
        this.warehouseMappings=warehouseMappings;
    }

    @Transactional
    public void clearPrimaryManagerForEmployee(UUID employeeId, UUID actor, UUID warehouseId) {
        lockOrganization();
        String filter=warehouseId==null?"primary_manager_employee_id=?":"primary_manager_employee_id=? AND id=?";
        var query=jdbc.sql("SELECT id FROM warehouses WHERE "+filter+" FOR UPDATE");
        List<byte[]> ids=warehouseId==null?query.param(bytes(employeeId)).query(byte[].class).list():query.params(bytes(employeeId),bytes(warehouseId)).query(byte[].class).list();
        for(byte[] raw:ids) {
            UUID id=uuid(raw); Map<String,Object> before=values(id);
            jdbc.sql("UPDATE warehouses SET primary_manager_employee_id=NULL,version=version+1 WHERE id=?").param(raw).update();
            record(actor,id,"PRIMARY_MANAGER_REMOVED",before,values(id),"Manager no longer meets active employee or warehouse assignment requirements.");
        }
    }

    @Transactional
    WarehouseResponse create(Jwt principal, MasterInput input) {
        UUID actor=authorization.requireSuperAdminGlobal(principal);
        String name=required(input.name(),150,"Warehouse name");
        String type=type(input.type());
        UUID id=UUID.randomUUID(); String code=allocateCode();
        jdbc.sql("INSERT INTO warehouses(id,warehouse_code,name,warehouse_type,description,address_line_1,address_line_2,city,state,postal_code,country_code,time_zone,contact_name,contact_email,contact_phone,operating_hours,lifecycle_status,ever_activated,allow_new_procurement,allow_new_sales_orders,allow_incoming_transfers,allow_outgoing_transfers) VALUES(:id,:code,:name,:type,:description,:line1,:line2,:city,:state,:postal,'IN',COALESCE(:zone,'Asia/Kolkata'),:contact,:email,:phone,CAST(:hours AS JSON),'DRAFT',FALSE,TRUE,TRUE,TRUE,TRUE)")
                .param("id",bytes(id)).param("code",code).param("name",name).param("type",type)
                .param("description",optional(input.description(),1000,"Description")).param("line1",optional(input.addressLine1(),200,"Address line 1"))
                .param("line2",optional(input.addressLine2(),200,"Address line 2")).param("city",optional(input.city(),100,"City"))
                .param("state",optional(input.state(),100,"State")).param("postal",postal(input.postalCode()))
                .param("zone",optional(input.timeZone(),64,"Time zone")).param("contact",optional(input.contactName(),150,"Contact name"))
                .param("email",email(input.contactEmail())).param("phone",optional(input.contactPhone(),32,"Contact phone"))
                .param("hours",json(input.operatingHours())).update();
        Map<String,Object> after=values(id);
        record(actor,id,"WAREHOUSE_CREATED",null,after,null);
        return response(id);
    }

    @Transactional
    WarehouseResponse get(Jwt principal, UUID id) {
        requireReadable(principal,id);
        return response(id,authorization.hasSuperAdminGlobal(principal));
    }

    @Transactional
    WarehousePage search(Jwt principal,String query,String status,String type,Integer page,Integer size) {
        boolean admin=authorization.hasSuperAdminGlobal(principal);
        if(!admin) authorization.requireActiveEmployee(principal);
        int p=page==null?0:page, n=size==null?25:size;
        if(p<0||n<1||n>100) throw new IllegalArgumentException("Page must be nonnegative and size must be between 1 and 100.");
        String lifecycle=status==null?null:oneOf(status,List.of("DRAFT","ACTIVE","SUSPENDED","CLOSING","CLOSED"),"Lifecycle status");
        String warehouseType=type==null?null:type(type);
        StringBuilder where=new StringBuilder(" WHERE 1=1"); Map<String,Object> args=new HashMap<>();
        if(!admin) {
            where.append(" AND EXISTS (SELECT 1 FROM employee_warehouse_assignments a JOIN employee_role_assignments r ON r.employee_id=a.employee_id AND r.warehouse_assignment_id=a.id WHERE a.warehouse_id=w.id AND a.employee_id=:actor AND a.active_marker=1 AND r.active_marker=1 AND r.role_code IN ('INVENTORY_MANAGER','PROCUREMENT_MANAGER','WAREHOUSE_STAFF','SALES_MANAGER','AUDITOR'))");
            args.put("actor",bytes(actor(principal)));
        }
        if(lifecycle!=null){where.append(" AND w.lifecycle_status=:status");args.put("status",lifecycle);}
        if(warehouseType!=null){where.append(" AND w.warehouse_type=:type");args.put("type",warehouseType);}
        if(query!=null&&!query.isBlank()) {
            if(query.length()>200) throw new IllegalArgumentException("Search text must not exceed 200 characters.");
            where.append(" AND (LOWER(w.warehouse_code) LIKE :q OR LOWER(w.name) LIKE :q OR LOWER(w.city) LIKE :q OR LOWER(w.state) LIKE :q OR LOWER(w.postal_code) LIKE :q)");
            args.put("q","%"+query.strip().toLowerCase(Locale.ROOT).replace("%","\\%").replace("_","\\_")+"%");
        }
        long total=jdbc.sql("SELECT COUNT(*) FROM warehouses w"+where).params(args).query(Long.class).single();
        args.put("limit",n);args.put("offset",(long)p*n);
        List<WarehouseResponse> rows=jdbc.sql("SELECT w.id FROM warehouses w"+where+" ORDER BY w.warehouse_code,w.id LIMIT :limit OFFSET :offset")
                .params(args).query((rs,row)->response(uuid(rs.getBytes(1)),admin)).list();
        return new WarehousePage(rows,p,n,total);
    }

    @Transactional
    WarehouseResponse update(Jwt principal,UUID id,MasterInput input,long expectedVersion,String reason,String addressChangeType) {
        UUID actor=authorization.requireSuperAdminGlobal(principal); lockOrganization(); Row row=lockWarehouse(id); checkVersion(row,expectedVersion);
        if(row.status.equals("CLOSED")) throw conflict("Closed warehouse master data cannot be changed.");
        Map<String,Object> before=values(id);
        if(!Objects.equals(before.get("addressLine1"),trim(input.addressLine1()))
                || !Objects.equals(before.get("city"),trim(input.city())) || !Objects.equals(before.get("state"),trim(input.state()))
                || !Objects.equals(before.get("postalCode"),trim(input.postalCode()))) {
            if(!"CORRECTION".equals(addressChangeType)) throw new IllegalArgumentException("Address changes must be corrections; physical relocation requires a new warehouse identity.");
        }
        jdbc.sql("UPDATE warehouses SET name=:name,warehouse_type=:type,description=:description,address_line_1=:line1,address_line_2=:line2,city=:city,state=:state,postal_code=:postal,time_zone=:zone,contact_name=:contact,contact_email=:email,contact_phone=:phone,operating_hours=CAST(:hours AS JSON),version=version+1 WHERE id=:id AND version=:version")
                .param("name",required(input.name(),150,"Warehouse name")).param("type",type(input.type()))
                .param("description",optional(input.description(),1000,"Description")).param("line1",optional(input.addressLine1(),200,"Address line 1"))
                .param("line2",optional(input.addressLine2(),200,"Address line 2")).param("city",optional(input.city(),100,"City"))
                .param("state",optional(input.state(),100,"State")).param("postal",postal(input.postalCode()))
                .param("zone",required(input.timeZone()==null?"Asia/Kolkata":input.timeZone(),64,"Time zone"))
                .param("contact",optional(input.contactName(),150,"Contact name")).param("email",email(input.contactEmail()))
                .param("phone",optional(input.contactPhone(),32,"Contact phone")).param("hours",json(input.operatingHours()))
                .param("id",bytes(id)).param("version",expectedVersion).update();
        Map<String,Object> after=values(id); record(actor,id,"MASTER_DATA_UPDATED",before,after,required(reason,1000,"Reason"));
        return response(id);
    }

    @Transactional
    WarehouseResponse activate(Jwt principal,UUID id,long expectedVersion) {
        UUID actor=authorization.requireSuperAdminGlobal(principal); lockOrganization(); Row row=lockWarehouse(id); checkVersion(row,expectedVersion);
        if(!row.status.equals("DRAFT")) throw conflict("Only draft warehouses can be activated.");
        ensureComplete(row); Map<String,Object> before=values(id);
        jdbc.sql("UPDATE warehouses SET lifecycle_status='ACTIVE',ever_activated=TRUE,version=version+1 WHERE id=? AND version=?").params(bytes(id),expectedVersion).update();
        Map<String,Object> after=values(id); record(actor,id,"WAREHOUSE_ACTIVATED",before,after,null); return response(id);
    }

    @Transactional
    WarehouseResponse suspend(Jwt principal,UUID id,long expectedVersion,String category,String reason) {
        UUID actor=authorization.requireSuperAdminGlobal(principal); lockOrganization(); Row row=lockWarehouse(id); checkVersion(row,expectedVersion);
        if(!row.status.equals("ACTIVE")) throw conflict("Only active warehouses can be suspended.");
        String kind=oneOf(category,List.of("ADMINISTRATIVE","TEMPORARY_OPERATIONAL","SAFETY"),"Suspension category");
        jdbc.sql("UPDATE warehouses SET lifecycle_status='SUSPENDED',suspension_category=?,safety_restriction=?,version=version+1 WHERE id=? AND version=?")
                .params(kind,kind.equals("SAFETY")?"SAFETY":null,bytes(id),expectedVersion).update();
        Map<String,Object> after=values(id); record(actor,id,"WAREHOUSE_SUSPENDED",Map.of("status","ACTIVE"),after,required(reason,1000,"Reason")); return response(id);
    }

    @Transactional
    WarehouseResponse resume(Jwt principal,UUID id,long expectedVersion) {
        UUID actor=authorization.requireSuperAdminGlobal(principal); lockOrganization(); Row row=lockWarehouse(id); checkVersion(row,expectedVersion);
        if(!row.status.equals("SUSPENDED")) throw conflict("Only suspended warehouses can be resumed.");
        if("SAFETY".equals(row.safety)) throw conflict("Clear the safety restriction through the audited operational-controls operation before resuming.");
        ensureComplete(row); Map<String,Object> before=values(id);
        jdbc.sql("UPDATE warehouses SET lifecycle_status='ACTIVE',suspension_category=NULL,safety_restriction=NULL,version=version+1 WHERE id=? AND version=?").params(bytes(id),expectedVersion).update();
        Map<String,Object> after=values(id); record(actor,id,"WAREHOUSE_RESUMED",before,after,null); return response(id);
    }

    @Transactional
    WarehouseResponse setControls(Jwt principal,UUID id,ControlsInput input) {
        UUID actor=authorization.requireSuperAdminGlobal(principal); lockOrganization(); Row row=lockWarehouse(id); checkVersion(row,input.expectedVersion());
        if(!row.status.equals("ACTIVE")&& !row.status.equals("SUSPENDED")) throw conflict("Operational controls can only be configured for active or suspended warehouses.");
        Map<String,Object> before=values(id);
        jdbc.sql("UPDATE warehouses SET allow_new_procurement=?,allow_new_sales_orders=?,allow_incoming_transfers=?,allow_outgoing_transfers=?,safety_restriction=?,version=version+1 WHERE id=? AND version=?")
                .params(input.allowNewProcurement(),input.allowNewSalesOrders(),input.allowIncomingTransfers(),input.allowOutgoingTransfers(),input.safetyRestriction()?"SAFETY":null,bytes(id),input.expectedVersion()).update();
        Map<String,Object> after=values(id); record(actor,id,"OPERATIONAL_CONTROLS_CHANGED",before,after,required(input.reason(),1000,"Reason")); return response(id);
    }

    @Transactional
    WarehouseResponse beginClosure(Jwt principal,UUID id,long expectedVersion,String reason) {
        UUID actor=authorization.requireSuperAdminGlobal(principal); lockOrganization(); Row row=lockWarehouse(id); checkVersion(row,expectedVersion);
        if(!row.status.equals("ACTIVE")&&!row.status.equals("SUSPENDED")) throw conflict("Only active or suspended warehouses can enter closing.");
        Map<String,Object> before=values(id);
        jdbc.sql("UPDATE warehouses SET closing_from_status=lifecycle_status,lifecycle_status='CLOSING',version=version+1 WHERE id=? AND version=?").params(bytes(id),expectedVersion).update();
        Map<String,Object> after=values(id); record(actor,id,"CLOSURE_STARTED",before,after,required(reason,1000,"Reason")); return response(id);
    }

    @Transactional
    WarehouseResponse cancelClosure(Jwt principal,UUID id,long expectedVersion,String reason) {
        UUID actor=authorization.requireSuperAdminGlobal(principal); lockOrganization(); Row row=lockWarehouse(id); checkVersion(row,expectedVersion);
        if(!row.status.equals("CLOSING")||row.closingFrom==null) throw conflict("Warehouse is not in a cancellable closing state.");
        if(row.closingFrom.equals("ACTIVE")) ensureComplete(row);
        Map<String,Object> before=values(id);
        jdbc.sql("UPDATE warehouses SET lifecycle_status=closing_from_status,closing_from_status=NULL,version=version+1 WHERE id=? AND version=?").params(bytes(id),expectedVersion).update();
        Map<String,Object> after=values(id); record(actor,id,"CLOSURE_CANCELLED",before,after,required(reason,1000,"Reason")); return response(id);
    }

    @Transactional
    ClosureEvaluation closureEligibility(Jwt principal,UUID id) {
        authorization.requireSuperAdminGlobal(principal); Row row=readRow(id);
        List<String> blockers=new ArrayList<>(); if(!row.status.equals("CLOSING")&&!(row.status.equals("DRAFT")&&!row.everActivated)) blockers.add("WAREHOUSE_NOT_CLOSING");
        if(row.everActivated && countPreviouslyActivatedOpen(id)==0) blockers.add("LAST_PREVIOUSLY_ACTIVATED_WAREHOUSE");
        blockers.addAll(warehouseMappings.warehouseClosureBlockers(id));
        return new ClosureEvaluation(id,row.status,blockers,List.of("STOCK_POSTINGS_AND_ALL_STOCK_BUCKETS","RESERVATIONS_AND_PROTECTIONS","PROCUREMENT_AND_SALES_COMMITMENTS","RECEIPTS_RETURNS_TRANSFERS_AND_ADJUSTMENTS","CUSTODY_COUNTS_AND_LOSS_RECOVERY"));
    }

    @Transactional
    WarehouseResponse close(Jwt principal,UUID id,long expectedVersion,String reason) {
        UUID actor=authorization.requireSuperAdminGlobal(principal); requireRecentReauthentication(principal,actor); lockOrganization(); Row row=lockWarehouse(id); checkVersion(row,expectedVersion);
        if(!row.status.equals("CLOSING")&&!(row.status.equals("DRAFT")&&!row.everActivated)) throw conflict("Warehouse must be in closing, or be an unused draft, before final closure.");
        if(row.everActivated && countPreviouslyActivatedOpen(id)==0) throw conflict("The last previously activated warehouse cannot be closed.");
        List<String> mappingBlockers=warehouseMappings.warehouseClosureBlockers(id);
        if(!mappingBlockers.isEmpty()) throw conflict("Warehouse has unresolved product mapping or stock dependencies: "+mappingBlockers);
        Map<String,Object> before=values(id);
        List<UUID> affected=jdbc.sql("SELECT employee_id FROM employee_warehouse_assignments WHERE warehouse_id=? AND active_marker=1").param(bytes(id)).query((rs,n)->uuid(rs.getBytes(1))).list();
        jdbc.sql("UPDATE employee_role_assignments SET revoked_at=CURRENT_TIMESTAMP(6),revoked_by=?,version=version+1 WHERE warehouse_id=? AND active_marker=1").params(bytes(actor),bytes(id)).update();
        jdbc.sql("UPDATE employee_warehouse_assignments SET revoked_at=CURRENT_TIMESTAMP(6),revoked_by=?,version=version+1 WHERE warehouse_id=? AND active_marker=1").params(bytes(actor),bytes(id)).update();
        if(!affected.isEmpty()) {
            jdbc.sql("UPDATE employees SET authorization_version=authorization_version+1,version=version+1 WHERE id IN (:ids)").param("ids",affected.stream().map(WarehouseService::bytes).toList()).update();
            jdbc.sql("UPDATE authentication_sessions SET revoked_at=CURRENT_TIMESTAMP(6),revoke_reason='AUTHORIZATION_CHANGED',version=version+1 WHERE employee_id IN (:ids) AND revoked_at IS NULL").param("ids",affected.stream().map(WarehouseService::bytes).toList()).update();
        }
        jdbc.sql("UPDATE warehouses SET lifecycle_status='CLOSED',closing_from_status=NULL,primary_manager_employee_id=NULL,version=version+1 WHERE id=? AND version=?").params(bytes(id),expectedVersion).update();
        Map<String,Object> after=values(id); record(actor,id,"WAREHOUSE_CLOSED",before,after,required(reason,1000,"Reason"));
        return response(id);
    }

    @Transactional
    WarehouseResponse primaryManager(Jwt principal,UUID id,UUID manager,long expectedVersion,String reason) {
        UUID actor=authorization.requireSuperAdminGlobal(principal); requireRecentReauthentication(principal,actor); lockOrganization(); Row row=lockWarehouse(id); checkVersion(row,expectedVersion);
        if(row.status.equals("CLOSED")) throw conflict("A closed warehouse cannot have a primary manager.");
        if(manager!=null) {
            boolean eligible=jdbc.sql("SELECT EXISTS(SELECT 1 FROM employees e JOIN employee_warehouse_assignments a ON a.employee_id=e.id AND a.warehouse_id=? AND a.active_marker=1 JOIN employee_role_assignments r ON r.employee_id=e.id AND r.warehouse_assignment_id=a.id AND r.role_code='INVENTORY_MANAGER' AND r.active_marker=1 WHERE e.id=? AND e.lifecycle_status='ACTIVE' AND e.account_locked=FALSE)")
                    .params(bytes(id),bytes(manager)).query(Boolean.class).single();
            if(!eligible) throw conflict("Primary manager must be active and assigned Inventory Manager scope for this warehouse.");
        }
        Map<String,Object> before=values(id);
        jdbc.sql("UPDATE warehouses SET primary_manager_employee_id=?,version=version+1 WHERE id=? AND version=?").params(bytes(manager),bytes(id),expectedVersion).update();
        Map<String,Object> after=values(id); record(actor,id,manager==null?"PRIMARY_MANAGER_REMOVED":"PRIMARY_MANAGER_DESIGNATED",before,after,required(reason,1000,"Reason")); return response(id);
    }

    @Transactional
    List<Map<String,Object>> history(Jwt principal,UUID id) {
        requireReadable(principal,id);
        return jdbc.sql("SELECT event_type,actor_employee_id,authorization_context,reason,before_values,after_values,occurred_at FROM warehouse_history WHERE warehouse_id=? ORDER BY occurred_at,id")
                .param(bytes(id)).query((rs,n)->Map.<String,Object>of("eventType",rs.getString(1),"actorId",uuid(rs.getBytes(2)).toString(),"authorizationContext",rs.getString(3),"reason",Objects.toString(rs.getString(4),""),"before",Objects.toString(rs.getString(5),""),"after",Objects.toString(rs.getString(6),""),"occurredAt",rs.getTimestamp(7).toInstant().toString())).list();
    }

    @Transactional
    Eligibility evaluate(Jwt principal,UUID id,String operation) {
        requireReadable(principal,id); Row row=readRow(id); String op=oneOf(operation,List.of("PROCUREMENT","SALES_ORDER","INCOMING_TRANSFER","OUTGOING_TRANSFER","PHYSICAL_RECEIPT","PHYSICAL_DISPATCH","EXISTING_COMMITMENT"),"Operation");
        List<String> blockers=new ArrayList<>();
        if(op.equals("EXISTING_COMMITMENT")) {
            if(!List.of("ACTIVE","SUSPENDED","CLOSING").contains(row.status)) blockers.add("LIFECYCLE_NOT_ELIGIBLE_FOR_COMPLETION");
            if(row.status.equals("SUSPENDED")&&"SAFETY".equals(row.safety)) blockers.add("SAFETY_SUSPENSION_BLOCKS_PHYSICAL_MOVEMENT");
        } else {
            if(!row.status.equals("ACTIVE")) blockers.add("WAREHOUSE_NOT_ACTIVE");
            if("SAFETY".equals(row.safety)&&(op.equals("PHYSICAL_RECEIPT")||op.equals("PHYSICAL_DISPATCH")||op.endsWith("TRANSFER"))) blockers.add("SAFETY_RESTRICTION");
            String flag=switch(op){case "PROCUREMENT"->"allow_new_procurement";case "SALES_ORDER"->"allow_new_sales_orders";case "INCOMING_TRANSFER"->"allow_incoming_transfers";case "OUTGOING_TRANSFER"->"allow_outgoing_transfers";default->null;};
            if(flag!=null&&!jdbc.sql("SELECT "+flag+" FROM warehouses WHERE id=?").param(bytes(id)).query(Boolean.class).single()) blockers.add("OPERATION_DISABLED");
        }
        return new Eligibility(id,op,blockers.isEmpty(),blockers);
    }

    private void requireReadable(Jwt principal,UUID id) { try { authorization.requireWarehouseRead(principal,id); } catch(org.springframework.security.access.AccessDeniedException denied) { throw notFound(); } }
    private void requireRecentReauthentication(Jwt principal,UUID actor) {
        try {
            UUID session=UUID.fromString(principal.getClaimAsString("sid")); Long version=principal.getClaim("authorization_version");
            if(version==null||!sessions.isRecentlyAuthenticated(session,actor,version,java.time.Duration.ofMinutes(5))) throw new org.springframework.security.access.AccessDeniedException("Recent reauthentication is required.");
        } catch(RuntimeException malformed) { throw new org.springframework.security.access.AccessDeniedException("Recent reauthentication is required."); }
    }
    private UUID actor(Jwt principal) { return UUID.fromString(principal.getSubject()); }
    private void lockOrganization() { jdbc.sql("SELECT lock_version FROM warehouse_organization_lock WHERE lock_key='LIFECYCLE' FOR UPDATE").query(Long.class).single(); }
    private Row lockWarehouse(UUID id) { return jdbc.sql("SELECT lifecycle_status,ever_activated,closing_from_status,safety_restriction,version,name,warehouse_type,address_line_1,city,state,postal_code,country_code FROM warehouses WHERE id=? FOR UPDATE").param(bytes(id)).query(WarehouseService::row).optional().orElseThrow(WarehouseService::notFound); }
    private Row readRow(UUID id) { return jdbc.sql("SELECT lifecycle_status,ever_activated,closing_from_status,safety_restriction,version,name,warehouse_type,address_line_1,city,state,postal_code,country_code FROM warehouses WHERE id=?").param(bytes(id)).query(WarehouseService::row).optional().orElseThrow(WarehouseService::notFound); }
    private static Row row(java.sql.ResultSet rs,int n) throws java.sql.SQLException { return new Row(rs.getString(1),rs.getBoolean(2),rs.getString(3),rs.getString(4),rs.getLong(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getString(9),rs.getString(10),rs.getString(11),rs.getString(12)); }
    private void checkVersion(UUID id,long v) { if(jdbc.sql("SELECT version FROM warehouses WHERE id=?").param(bytes(id)).query(Long.class).single()!=v) throw conflict("Warehouse changed; reload and retry."); }
    private void checkVersion(Row r,long v) { if(r.version!=v) throw conflict("Warehouse changed; reload and retry."); }
    private void transition(UUID id,long version,String status,String safety) { jdbc.sql("UPDATE warehouses SET lifecycle_status=?,safety_restriction=?,version=version+1 WHERE id=? AND version=?").params(status,safety,bytes(id),version).update(); }
    private void ensureComplete(Row r) { if(blank(r.name)||r.type==null||blank(r.address1)||blank(r.city)||blank(r.state)||blank(r.postal)||!"IN".equals(r.country)) throw conflict("Warehouse name, supported type and complete Indian address are required before activation."); }
    private long countPreviouslyActivatedOpen(UUID excluding) { return jdbc.sql("SELECT COUNT(*) FROM warehouses WHERE ever_activated=TRUE AND lifecycle_status<>'CLOSED' AND id<>?").param(bytes(excluding)).query(Long.class).single(); }
    private String allocateCode() {
        long next=jdbc.sql("SELECT next_value FROM warehouse_code_allocator WHERE allocator_key='WAREHOUSE' FOR UPDATE").query(Long.class).single();
        while(true) {
            String candidate="WH-"+String.format(Locale.ROOT,"%06d",next++);
            jdbc.sql("UPDATE warehouse_code_allocator SET next_value=? WHERE allocator_key='WAREHOUSE'").param(next).update();
            if(jdbc.sql("SELECT COUNT(*) FROM warehouses WHERE warehouse_code=?").param(candidate).query(Long.class).single()==0)return candidate;
        }
    }
    private Map<String,Object> values(UUID id) {
        return jdbc.sql("SELECT warehouse_code,name,warehouse_type,description,address_line_1,address_line_2,city,state,postal_code,country_code,time_zone,contact_name,contact_email,contact_phone,operating_hours,lifecycle_status,ever_activated,safety_restriction,allow_new_procurement,allow_new_sales_orders,allow_incoming_transfers,allow_outgoing_transfers,primary_manager_employee_id,closing_from_status,version FROM warehouses WHERE id=?").param(bytes(id)).query((rs,n)->{
            Map<String,Object> v=new LinkedHashMap<>(); String[] keys={"warehouseCode","name","type","description","addressLine1","addressLine2","city","state","postalCode","countryCode","timeZone","contactName","contactEmail","contactPhone","operatingHours","lifecycleStatus","everActivated","safetyRestriction","allowNewProcurement","allowNewSalesOrders","allowIncomingTransfers","allowOutgoingTransfers","primaryManagerEmployeeId","closingFromStatus","version"};
            for(int i=1;i<=keys.length;i++){Object value=rs.getObject(i);if(value instanceof byte[] b)value=uuid(b).toString();v.put(keys[i-1],value);} return v;
        }).optional().orElseThrow(WarehouseService::notFound);
    }
    private WarehouseResponse response(UUID id) { return response(id,true); }
    private WarehouseResponse response(UUID id,boolean includeAdvisories) { Map<String,Object> v=values(id); return new WarehouseResponse(id,(String)v.get("warehouseCode"),(String)v.get("name"),(String)v.get("type"),(String)v.get("description"),(String)v.get("addressLine1"),(String)v.get("addressLine2"),(String)v.get("city"),(String)v.get("state"),(String)v.get("postalCode"),(String)v.get("countryCode"),(String)v.get("timeZone"),(String)v.get("contactName"),(String)v.get("contactEmail"),(String)v.get("contactPhone"),Objects.toString(v.get("operatingHours"),null),(String)v.get("lifecycleStatus"),Boolean.TRUE.equals(v.get("everActivated")),(String)v.get("safetyRestriction"),Boolean.TRUE.equals(v.get("allowNewProcurement")),Boolean.TRUE.equals(v.get("allowNewSalesOrders")),Boolean.TRUE.equals(v.get("allowIncomingTransfers")),Boolean.TRUE.equals(v.get("allowOutgoingTransfers")),(String)v.get("primaryManagerEmployeeId"),((Number)v.get("version")).longValue(),includeAdvisories?advisories(id,(String)v.get("name"),(String)v.get("addressLine1"),(String)v.get("city"),(String)v.get("state"),(String)v.get("postalCode")):List.of()); }
    private List<String> advisories(UUID id,String name,String line1,String city,String state,String postal) {
        List<String> warnings=new ArrayList<>();
        if(jdbc.sql("SELECT COUNT(*) FROM warehouses WHERE id<>? AND LOWER(TRIM(name))=LOWER(TRIM(?))").params(bytes(id),name).query(Long.class).single()>0) warnings.add("DUPLICATE_NAME");
        if(line1!=null&&city!=null&&state!=null&&postal!=null&&jdbc.sql("SELECT COUNT(*) FROM warehouses WHERE id<>? AND LOWER(TRIM(address_line_1))=LOWER(TRIM(?)) AND LOWER(TRIM(city))=LOWER(TRIM(?)) AND LOWER(TRIM(state))=LOWER(TRIM(?)) AND postal_code=?").params(bytes(id),line1,city,state,postal).query(Long.class).single()>0) warnings.add("DUPLICATE_ADDRESS");
        return List.copyOf(warnings);
    }
    private void record(UUID actor,UUID id,String event,Map<String,?> before,Map<String,?> after,String reason) {
        String context="SUPER_ADMIN:GLOBAL"; Timestamp now=Timestamp.from(clock.instant());
        jdbc.sql("INSERT INTO warehouse_history(id,warehouse_id,event_type,actor_employee_id,authorization_context,reason,before_values,after_values,occurred_at) VALUES(?,?,?,?,?,?,CAST(? AS JSON),CAST(? AS JSON),?)")
                .params(bytes(UUID.randomUUID()),bytes(id),event,bytes(actor),context,reason,json(before),json(after),now).update();
        audit.recordWarehouseChange(actor,context,id,event,before,after,reason==null?event:reason);
    }
    private String json(Object value) { try { return value==null?null:json.writeValueAsString(value); } catch(Exception e) { throw new IllegalStateException("Unable to serialize warehouse values.",e); } }
    private static String type(String value) { return oneOf(value,TYPES,"Warehouse type"); }
    private static String oneOf(String value,List<String> allowed,String name) { if(value==null||!allowed.contains(value.strip().toUpperCase(Locale.ROOT))) throw new IllegalArgumentException(name+" is unsupported."); return value.strip().toUpperCase(Locale.ROOT); }
    private static String required(String value,int max,String name) { String v=trim(value);if(v==null)throw new IllegalArgumentException(name+" is required.");if(v.length()>max)throw new IllegalArgumentException(name+" must not exceed "+max+" characters.");return v; }
    private static String optional(String value,int max,String name) { String v=trim(value);if(v!=null&&v.length()>max)throw new IllegalArgumentException(name+" must not exceed "+max+" characters.");return v; }
    private static String trim(String v) { return v==null||v.isBlank()?null:v.strip(); }
    private static boolean blank(String v) { return v==null||v.isBlank(); }
    private static String postal(String v) { String s=optional(v,12,"Postal code");if(s!=null&&!s.matches("[1-9][0-9]{5}"))throw new IllegalArgumentException("Postal code must be a valid six-digit Indian PIN code.");return s; }
    private static String email(String v) { String s=optional(v,254,"Contact email");if(s!=null&&!s.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$"))throw new IllegalArgumentException("Contact email is invalid.");return s; }
    private static byte[] bytes(UUID value) { return value==null?null:ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array(); }
    private static UUID uuid(byte[] b) { ByteBuffer x=ByteBuffer.wrap(b);return new UUID(x.getLong(),x.getLong()); }
    private static ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND,"Warehouse not found."); }
    private static ResponseStatusException conflict(String m) { return new ResponseStatusException(HttpStatus.CONFLICT,m); }

    record MasterInput(String name,String type,String description,String addressLine1,String addressLine2,String city,String state,String postalCode,String timeZone,String contactName,String contactEmail,String contactPhone,Object operatingHours) { }
    record ControlsInput(boolean allowNewProcurement,boolean allowNewSalesOrders,boolean allowIncomingTransfers,boolean allowOutgoingTransfers,boolean safetyRestriction,long expectedVersion,String reason) { }
    record WarehouseResponse(UUID id,String warehouseCode,String name,String type,String description,String addressLine1,String addressLine2,String city,String state,String postalCode,String countryCode,String timeZone,String contactName,String contactEmail,String contactPhone,String operatingHours,String lifecycleStatus,boolean everActivated,String safetyRestriction,boolean allowNewProcurement,boolean allowNewSalesOrders,boolean allowIncomingTransfers,boolean allowOutgoingTransfers,String primaryManagerEmployeeId,long version,List<String> advisoryWarnings) { }
    record WarehousePage(List<WarehouseResponse> content,int page,int size,long totalElements) { }
    record ClosureEvaluation(UUID warehouseId,String lifecycleStatus,List<String> blockers,List<String> deferredDependencies) { }
    record Eligibility(UUID warehouseId,String operation,boolean eligible,List<String> blockers) { }
    private record Row(String status,boolean everActivated,String closingFrom,String safety,long version,String name,String type,String address1,String city,String state,String postal,String country) { }
}
