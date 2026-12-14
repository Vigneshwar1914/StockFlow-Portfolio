package com.stockflow.supplier;

import com.stockflow.auth.AuthenticationSessionService;
import com.stockflow.auth.SessionRevocationReason;
import com.stockflow.employee.AuthorizationService;
import com.stockflow.platform.audit.BusinessAuditService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;


@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
class SupplierCatalogueService {
    private static final Duration REAUTH_WINDOW=Duration.ofMinutes(5);
    private final JdbcClient jdbc;
    private final AuthorizationService authorization;
    private final AuthenticationSessionService sessions;
    private final BusinessAuditService audit;
    private final SupplierOfferDependencyService offerDependencies;
    private final Clock clock;
    private final JsonMapper json;

    SupplierCatalogueService(JdbcClient jdbc, AuthorizationService authorization, AuthenticationSessionService sessions,
                             BusinessAuditService audit, SupplierOfferDependencyService offerDependencies, Clock clock, JsonMapper json) {
        this.jdbc=jdbc; this.authorization=authorization; this.sessions=sessions; this.audit=audit; this.offerDependencies=offerDependencies; this.clock=clock; this.json=json;
    }

    SupplierResponse create(Jwt principal, SupplierInput input) {
        UUID actor=maker(principal);
        if(input==null) throw new IllegalArgumentException("Supplier draft fields are required.");
        String code=allocateCode(); UUID id=UUID.randomUUID();
        String legal=optionalText(input.legalName(),200,"Legal name");
        String trading=optionalText(input.tradingName(),200,"Trading name");
        String type=type(input.supplierType()); String gst=gstStatus(input.gstRegistrationStatus());
        String gstin=gst.equals("REGISTERED")?GstinValidator.normalizeAndValidate(input.gstin()):null;
        if(!gst.equals("REGISTERED") && input.gstin()!=null) throw new IllegalArgumentException("GSTIN is allowed only for a registered supplier.");
        String description=optionalText(input.description(),2000,"Description"), notes=optionalText(input.internalNotes(),2000,"Internal notes");
        Integer lead=nonnegative(input.leadTimeDays(),"Lead time"); BigDecimal minimum=money(input.minimumOrderValue());
        Payment payment=payment(input.paymentTermType(),input.creditDays());
        try {
            jdbc.sql("INSERT INTO suppliers(id,supplier_code,legal_name,trading_name,supplier_type,gst_registration_status,gstin,description,payment_term_type,credit_days,lead_time_days,minimum_order_value,internal_notes) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)")
                    .params(bytes(id),code,legal,trading,type,gst,gstin,description,payment.type(),payment.days(),lead,minimum,notes).update();
        } catch(DataIntegrityViolationException duplicate) {
            throw conflict("Supplier code or GSTIN is already in use.");
        }
        Map<String,Object> after=snapshot(id);
        audit.recordSupplierChange(actor,context(principal),id,"CREATED",null,after,null);
        return response(id,principal);
    }

    SupplierResponse get(Jwt principal, UUID id) {
        authorizeRead(principal);
        return response(id,principal);
    }

    SupplierPage search(Jwt principal, String search, String lifecycle, String gstin, int page, int size) {
        authorizeRead(principal);
        if(page<0 || size<1 || size>100) throw new IllegalArgumentException("Page size must be between 1 and 100.");
        if(search!=null && search.length()>200) throw new IllegalArgumentException("Search is too long.");
        if(lifecycle!=null && !List.of("DRAFT","PENDING_APPROVAL","ACTIVE","SUSPENDED","ARCHIVED").contains(lifecycle)) throw new IllegalArgumentException("Invalid supplier lifecycle status.");
        List<Object> params=new ArrayList<>(); StringBuilder where=new StringBuilder(" WHERE 1=1");
        if(search!=null && !search.isBlank()) { where.append(" AND (s.supplier_code LIKE ? OR LOWER(COALESCE(s.legal_name,'')) LIKE ?)"); String q="%"+escapeLike(search.strip().toLowerCase(java.util.Locale.ROOT))+"%"; params.add(q);params.add(q); }
        if(gstin!=null && !gstin.isBlank()) {
            if(!canManage(principal)) throw denied();
            where.append(" AND s.gstin=?"); params.add(GstinValidator.normalizeAndValidate(gstin));
        }
        if(lifecycle!=null) { where.append(" AND s.lifecycle_status=?"); params.add(lifecycle); }
        Long total=jdbc.sql("SELECT COUNT(*) FROM suppliers s"+where).params(params).query(Long.class).single();
        params.add(size);params.add((long)page*size);
        boolean full=canManage(principal);
        List<SupplierSummary> results=jdbc.sql("""
                SELECT s.id,s.supplier_code,s.legal_name,s.trading_name,s.supplier_type,s.gst_registration_status,s.gstin,
                       s.description,s.payment_term_type,s.credit_days,s.lead_time_days,s.minimum_order_value,s.internal_notes,
                       s.lifecycle_status,s.version,
                       EXISTS(SELECT 1 FROM suppliers d WHERE d.id<>s.id AND LOWER(d.legal_name)=LOWER(s.legal_name)) duplicate_name,
                       EXISTS(SELECT 1 FROM supplier_contacts c JOIN supplier_contacts d ON d.supplier_id<>c.supplier_id AND d.active=TRUE
                         WHERE c.supplier_id=s.id AND c.active=TRUE AND ((c.email IS NOT NULL AND LOWER(c.email)=LOWER(d.email)) OR (c.phone IS NOT NULL AND c.phone=d.phone))) duplicate_contact
                FROM suppliers s
                """+where+" ORDER BY s.supplier_code,s.id LIMIT ? OFFSET ?").params(params)
                .query((rs,n)->new SupplierSummary(uuid(rs.getBytes(1)),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),
                        rs.getString(6),full?rs.getString(7):null,rs.getString(8),full?rs.getString(9):null,full?(Integer)rs.getObject(10):null,
                        full?(Integer)rs.getObject(11):null,full?rs.getBigDecimal(12):null,full?rs.getString(13):null,rs.getString(14),rs.getLong(15),
                        warnings(rs.getBoolean(16),rs.getBoolean(17)))).list();
        return new SupplierPage(results,page,size,total);
    }

    SupplierResponse update(Jwt principal, UUID id, SupplierInput input, Long expectedVersion) {
        UUID actor=maker(principal); lockSupplier(id); Row old=read(id);
        if(expectedVersion==null || expectedVersion!=old.version()) throw conflict("Supplier changed; reload and retry.");
        writable(old);
        if(input==null) throw new IllegalArgumentException("Supplier fields are required.");
        if(!old.status().equals("DRAFT") && ((input.legalName()!=null && !same(old.legalName(),optionalText(input.legalName(),200,"Legal name")))
                || (input.gstin()!=null && !same(old.gstin(),input.gstin().strip().toUpperCase(java.util.Locale.ROOT)))
                || !same(old.gstStatus(),input.gstRegistrationStatus()==null?old.gstStatus():gstStatus(input.gstRegistrationStatus()))))
            throw conflict("Legal name and GST registration changes require a sensitive amendment.");
        if(!old.status().equals("DRAFT") && input.supplierType()!=null && !same(old.type(),type(input.supplierType()))) throw conflict("Supplier type is immutable after draft submission.");
        String legal=input.legalName()==null?old.legalName():optionalText(input.legalName(),200,"Legal name"),
                trading=input.tradingName()==null?old.tradingName():optionalText(input.tradingName(),200,"Trading name");
        String nextGst=input.gstRegistrationStatus()==null?old.gstStatus():gstStatus(input.gstRegistrationStatus());
        if(!nextGst.equals("REGISTERED") && input.gstin()!=null) throw new IllegalArgumentException("GSTIN is allowed only for a registered supplier.");
        String nextGstin=nextGst.equals("REGISTERED")?GstinValidator.normalizeAndValidate(input.gstin()==null?old.gstin():input.gstin()):null;
        String desc=input.description()==null?old.description():optionalText(input.description(),2000,"Description"),
                notes=input.internalNotes()==null?old.notes():optionalText(input.internalNotes(),2000,"Internal notes");
        Integer lead=input.leadTimeDays()==null?old.lead():nonnegative(input.leadTimeDays(),"Lead time");
        BigDecimal minimum=input.minimumOrderValue()==null?old.minimum():money(input.minimumOrderValue());
        Payment p=input.paymentTermType()==null?new Payment(old.paymentType(),old.creditDays()):payment(input.paymentTermType(),input.creditDays());
        try {
            jdbc.sql("UPDATE suppliers SET legal_name=?,trading_name=?,supplier_type=?,gst_registration_status=?,gstin=?,description=?,payment_term_type=?,credit_days=?,lead_time_days=?,minimum_order_value=?,internal_notes=?,version=version+1 WHERE id=? AND version=?")
                    .params(legal,trading,input.supplierType()==null?old.type():type(input.supplierType()),nextGst,nextGstin,desc,p.type(),p.days(),lead,minimum,notes,bytes(id),expectedVersion).update();
        } catch(DataIntegrityViolationException duplicate) { throw conflict("GSTIN is already assigned to another supplier."); }
        audit.recordSupplierChange(actor,context(principal),id,"UPDATED",old.values(),snapshot(id),null);
        return response(id,principal);
    }

    UUID addContact(Jwt principal, UUID id, ContactInput input) {
        UUID actor=maker(principal); lockSupplier(id); Row supplier=read(id); writable(supplier);
        validateContact(input); UUID contact=UUID.randomUUID();
        if(Boolean.TRUE.equals(input.primary())) jdbc.sql("UPDATE supplier_contacts SET is_primary=FALSE,version=version+1 WHERE supplier_id=? AND active=TRUE AND is_primary=TRUE").param(bytes(id)).update();
        jdbc.sql("INSERT INTO supplier_contacts(id,supplier_id,contact_name,designation,email,phone,is_primary,active) VALUES(?,?,?,?,?,?,?,TRUE)")
                .params(bytes(contact),bytes(id),input.name().strip(),optionalText(input.designation(),120,"Designation"),email(input.email()),phone(input.phone()),Boolean.TRUE.equals(input.primary())).update();
        jdbc.sql("UPDATE suppliers SET version=version+1 WHERE id=?").param(bytes(id)).update();
        audit.recordSupplierChange(actor,context(principal),id,"CONTACT_ADDED",null,contactValues(contact,input),null);
        return contact;
    }

    UUID replaceContact(Jwt principal,UUID id,UUID contactId,ContactInput input) {
        UUID actor=maker(principal);lockSupplier(id);Row supplier=read(id);writable(supplier);validateContact(input);
        ContactResponse old=jdbc.sql("SELECT id,contact_name,designation,email,phone,is_primary,active FROM supplier_contacts WHERE id=? AND supplier_id=? FOR UPDATE")
                .params(bytes(contactId),bytes(id)).query((rs,n)->new ContactResponse(uuid(rs.getBytes(1)),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getBoolean(6),rs.getBoolean(7))).optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Supplier contact not found."));
        if(supplier.status().equals("ACTIVE") && old.active() && old.primary() && !Boolean.TRUE.equals(input.primary()))
            throw conflict("An active supplier must retain a usable primary contact.");
        jdbc.sql("UPDATE supplier_contacts SET active=FALSE,is_primary=FALSE,version=version+1 WHERE id=?").param(bytes(contactId)).update();
        UUID replacement=UUID.randomUUID();
        if(Boolean.TRUE.equals(input.primary())) jdbc.sql("UPDATE supplier_contacts SET is_primary=FALSE,version=version+1 WHERE supplier_id=? AND active=TRUE AND is_primary=TRUE").param(bytes(id)).update();
        jdbc.sql("INSERT INTO supplier_contacts(id,supplier_id,contact_name,designation,email,phone,is_primary,active) VALUES(?,?,?,?,?,?,?,TRUE)")
                .params(bytes(replacement),bytes(id),input.name().strip(),optionalText(input.designation(),120,"Designation"),email(input.email()),phone(input.phone()),Boolean.TRUE.equals(input.primary())).update();
        jdbc.sql("UPDATE suppliers SET version=version+1 WHERE id=?").param(bytes(id)).update();
        audit.recordSupplierChange(actor,context(principal),id,"CONTACT_CHANGED",contactValues(old),contactValues(replacement,input),null);
        return replacement;
    }

    void deactivateContact(Jwt principal,UUID id,UUID contactId,String reason) {
        UUID actor=maker(principal);requiredReason(reason);lockSupplier(id);Row supplier=read(id);writable(supplier);
        ContactResponse old=jdbc.sql("SELECT id,contact_name,designation,email,phone,is_primary,active FROM supplier_contacts WHERE id=? AND supplier_id=? AND active=TRUE FOR UPDATE")
                .params(bytes(contactId),bytes(id)).query((rs,n)->new ContactResponse(uuid(rs.getBytes(1)),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getBoolean(6),rs.getBoolean(7))).optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Active supplier contact not found."));
        if(supplier.status().equals("ACTIVE") && old.primary())
            throw conflict("An active supplier must retain a usable primary contact.");
        int changed=jdbc.sql("UPDATE supplier_contacts SET active=FALSE,is_primary=FALSE,version=version+1 WHERE id=? AND supplier_id=? AND active=TRUE")
                .params(bytes(contactId),bytes(id)).update();
        if(changed!=1) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Active supplier contact not found.");
        jdbc.sql("UPDATE suppliers SET version=version+1 WHERE id=?").param(bytes(id)).update();
        audit.recordSupplierChange(actor,context(principal),id,"CONTACT_DEACTIVATED",contactValues(old),null,reason.strip());
    }

    UUID addAddress(Jwt principal, UUID id, AddressInput input) {
        UUID actor=maker(principal); lockSupplier(id); Row supplier=read(id); writable(supplier); validateAddress(input);
        String addressType=input.type().strip().toUpperCase(java.util.Locale.ROOT);
        if(!List.of("REGISTERED","BILLING","DISPATCH").contains(addressType)) throw new IllegalArgumentException("Unsupported supplier address type.");
        if(addressType.equals("REGISTERED") && !supplier.status().equals("DRAFT")) throw conflict("Registered address changes require a sensitive amendment.");
        UUID address=UUID.randomUUID();
        if(Boolean.TRUE.equals(input.defaultAddress())) jdbc.sql("UPDATE supplier_addresses SET is_default=FALSE,version=version+1 WHERE supplier_id=? AND address_type=? AND active=TRUE AND is_default=TRUE").params(bytes(id),addressType).update();
        jdbc.sql("INSERT INTO supplier_addresses(id,supplier_id,address_type,address_line1,address_line2,city,state,postal_code,country_code,is_default,active) VALUES(?,?,?,?,?,?,?,?, 'IN',?,TRUE)")
                .params(bytes(address),bytes(id),addressType,input.line1().strip(),optionalText(input.line2(),200,"Address line 2"),input.city().strip(),input.state().strip(),postal(input.postalCode()),Boolean.TRUE.equals(input.defaultAddress())).update();
        jdbc.sql("UPDATE suppliers SET version=version+1 WHERE id=?").param(bytes(id)).update();
        audit.recordSupplierChange(actor,context(principal),id,"ADDRESS_ADDED",null,addressValues(address,addressType,input,Boolean.TRUE.equals(input.defaultAddress())),null);
        return address;
    }

    UUID replaceAddress(Jwt principal,UUID id,UUID addressId,AddressInput input) {
        UUID actor=maker(principal);lockSupplier(id);Row supplier=read(id);writable(supplier);validateAddress(input);
        String type=input.type().strip().toUpperCase(java.util.Locale.ROOT);
        AddressResponse old=jdbc.sql("SELECT id,address_type,address_line1,address_line2,city,state,postal_code,country_code,is_default,active FROM supplier_addresses WHERE id=? AND supplier_id=? FOR UPDATE")
                .params(bytes(addressId),bytes(id)).query((rs,n)->new AddressResponse(uuid(rs.getBytes(1)),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getBoolean(9),rs.getBoolean(10))).optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Supplier address not found."));
        if(!old.type().equals(type)) throw new IllegalArgumentException("Address type is immutable.");
        if(type.equals("REGISTERED") && !supplier.status().equals("DRAFT")) throw conflict("Registered address changes require a sensitive amendment.");
        jdbc.sql("UPDATE supplier_addresses SET active=FALSE,is_default=FALSE,version=version+1 WHERE id=?").param(bytes(addressId)).update();
        UUID replacement=UUID.randomUUID();
        if(Boolean.TRUE.equals(input.defaultAddress())) jdbc.sql("UPDATE supplier_addresses SET is_default=FALSE,version=version+1 WHERE supplier_id=? AND address_type=? AND active=TRUE AND is_default=TRUE").params(bytes(id),type).update();
        jdbc.sql("INSERT INTO supplier_addresses(id,supplier_id,address_type,address_line1,address_line2,city,state,postal_code,country_code,is_default,active) VALUES(?,?,?,?,?,?,?,?, 'IN',?,TRUE)")
                .params(bytes(replacement),bytes(id),type,input.line1().strip(),optionalText(input.line2(),200,"Address line 2"),input.city().strip(),input.state().strip(),postal(input.postalCode()),Boolean.TRUE.equals(input.defaultAddress())).update();
        jdbc.sql("UPDATE suppliers SET version=version+1 WHERE id=?").param(bytes(id)).update();
        audit.recordSupplierChange(actor,context(principal),id,"ADDRESS_CHANGED",addressValues(old),addressValues(replacement,type,input,Boolean.TRUE.equals(input.defaultAddress())),null);
        return replacement;
    }

    void deactivateAddress(Jwt principal,UUID id,UUID addressId,String reason) {
        UUID actor=maker(principal);requiredReason(reason);lockSupplier(id);Row supplier=read(id);writable(supplier);
        AddressResponse old=jdbc.sql("SELECT id,address_type,address_line1,address_line2,city,state,postal_code,country_code,is_default,active FROM supplier_addresses WHERE id=? AND supplier_id=? AND active=TRUE FOR UPDATE")
                .params(bytes(addressId),bytes(id)).query((rs,n)->new AddressResponse(uuid(rs.getBytes(1)),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getBoolean(9),rs.getBoolean(10))).optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Active supplier address not found."));
        String type=old.type();
        if(type.equals("REGISTERED") && !supplier.status().equals("DRAFT")) throw conflict("Registered address changes require a sensitive amendment.");
        jdbc.sql("UPDATE supplier_addresses SET active=FALSE,is_default=FALSE,version=version+1 WHERE id=?").param(bytes(addressId)).update();
        jdbc.sql("UPDATE suppliers SET version=version+1 WHERE id=?").param(bytes(id)).update();
        audit.recordSupplierChange(actor,context(principal),id,"ADDRESS_DEACTIVATED",addressValues(old),null,reason.strip());
    }

    SupplierResponse submit(Jwt principal, UUID id, Long expectedVersion) {
        UUID actor=maker(principal); lockSupplier(id); Row supplier=read(id); writable(supplier); requireVersion(supplier,expectedVersion);
        if(!supplier.status().equals("DRAFT")) throw conflict("Only draft suppliers can be submitted.");
        String missing=activationMissing(id,supplier);
        if(missing!=null) throw new IllegalArgumentException("Supplier is incomplete: "+missing+".");
        long version=supplier.version()+1;
        jdbc.sql("UPDATE suppliers SET lifecycle_status='PENDING_APPROVAL',version=version+1 WHERE id=? AND version=?").params(bytes(id),supplier.version()).update();
        String snap=json(snapshot(id));
        jdbc.sql("INSERT INTO supplier_approval_history(id,supplier_id,submitted_version,maker_employee_id,decision,occurred_at,snapshot) VALUES(?,?,?,?,'SUBMITTED',?,CAST(? AS JSON))")
                .params(bytes(UUID.randomUUID()),bytes(id),version,bytes(actor),Timestamp.from(clock.instant()),snap).update();
        audit.recordSupplierChange(actor,context(principal),id,"SUBMITTED",supplier.values(),snapshot(id),null);
        return response(id,principal);
    }

    SupplierResponse decide(Jwt principal, UUID id, Long submittedVersion, String decision, String reason) {
        UUID reviewer=recentSuperAdmin(principal); lockSupplier(id); Row supplier=read(id);
        requiredReason(reason);
        if(!supplier.status().equals("PENDING_APPROVAL") || submittedVersion==null || supplier.version()!=submittedVersion)
            throw conflict("Supplier approval is stale or no longer pending.");
        var submitted=jdbc.sql("SELECT maker_employee_id,snapshot FROM supplier_approval_history WHERE supplier_id=? AND decision='SUBMITTED' AND submitted_version=? ORDER BY occurred_at DESC,id DESC LIMIT 1 FOR UPDATE")
                .params(bytes(id),submittedVersion).query((rs,n)->new Submission(uuid(rs.getBytes(1)),rs.getString(2))).optional().orElseThrow(()->conflict("Submitted supplier version was not found."));
        if(reviewer.equals(submitted.maker())) throw denied();
        String outcome=decision==null?"":decision.strip().toUpperCase(java.util.Locale.ROOT);
        if(!List.of("APPROVED","RETURNED","REJECTED").contains(outcome)) throw new IllegalArgumentException("Decision must be APPROVED, RETURNED or REJECTED.");
        String target=outcome.equals("APPROVED")?"ACTIVE":"DRAFT";
        if(outcome.equals("APPROVED")) { String missing=activationMissing(id,supplier); if(missing!=null) throw conflict("Supplier is no longer eligible for activation: "+missing+"."); }
        Map<String,Object> before=supplier.values();
        jdbc.sql("UPDATE suppliers SET lifecycle_status=?,version=version+1 WHERE id=? AND version=?").params(target,bytes(id),submittedVersion).update();
        jdbc.sql("INSERT INTO supplier_approval_history(id,supplier_id,submitted_version,maker_employee_id,reviewer_employee_id,decision,reason,occurred_at,snapshot) VALUES(?,?,?,?,?,?,?, ?,CAST(? AS JSON))")
                .params(bytes(UUID.randomUUID()),bytes(id),submittedVersion,bytes(submitted.maker()),bytes(reviewer),outcome,reason.strip(),Timestamp.from(clock.instant()),submitted.snapshot()).update();
        audit.recordSupplierChange(reviewer,context(principal),id,"APPROVAL_"+outcome,before,snapshot(id),reason.strip());
        return response(id,principal);
    }

    SupplierResponse withdraw(Jwt principal, UUID id, Long submittedVersion, String reason) {
        UUID actor=maker(principal); requiredReason(reason); lockSupplier(id); Row supplier=read(id); requireVersion(supplier,submittedVersion);
        if(!supplier.status().equals("PENDING_APPROVAL")) throw conflict("Supplier is not pending approval.");
        Submission submission=latestSubmission(id,submittedVersion);
        if(!actor.equals(submission.maker())) throw denied();
        jdbc.sql("UPDATE suppliers SET lifecycle_status='DRAFT',version=version+1 WHERE id=? AND version=?").params(bytes(id),submittedVersion).update();
        appendDecision(id,submittedVersion,actor,null,"WITHDRAWN",reason,submission.snapshot());
        audit.recordSupplierChange(actor,context(principal),id,"WITHDRAWN",supplier.values(),snapshot(id),reason.strip());
        return response(id,principal);
    }

    SupplierResponse transition(Jwt principal, UUID id, Long expectedVersion, String action, String reason) {
        UUID actor=maker(principal); requiredReason(reason); lockSupplier(id); Row supplier=read(id); requireVersion(supplier,expectedVersion);
        String target=switch(action) {
            case "suspend" -> supplier.status().equals("ACTIVE")?"SUSPENDED":null;
            case "reinstate" -> supplier.status().equals("SUSPENDED")?"ACTIVE":null;
            case "archive" -> (supplier.status().equals("SUSPENDED")||supplier.status().equals("DRAFT"))?"ARCHIVED":null;
            case "restore" -> supplier.status().equals("ARCHIVED")?"SUSPENDED":null;
            default -> null;
        };
        if(target==null) throw conflict("Supplier lifecycle transition is not allowed.");
        if(action.equals("reinstate")) {
            String missing=activationMissing(id,supplier);
            if(missing!=null) throw conflict("Supplier is no longer eligible for reinstatement: "+missing+".");
        }
        if(action.equals("archive")) {
            Integer pending=jdbc.sql("SELECT COUNT(*) FROM supplier_amendments WHERE supplier_id=? AND status='PENDING'").param(bytes(id)).query(Integer.class).single();
            if(pending>0) throw conflict("Pending supplier amendments block archival.");
            if(offerDependencies.countActiveSupplierOffers(id)>0) throw conflict("Active supplier offers must be explicitly deactivated before archival.");
            Integer openOrders=jdbc.sql("SELECT COUNT(*) FROM purchase_orders WHERE supplier_id=? AND status IN ('PENDING_APPROVAL','APPROVED','PARTIALLY_RECEIVED')")
                    .param(bytes(id)).query(Integer.class).single();
            if(openOrders>0) throw conflict("Open purchase orders must be completed or rejected before supplier archival.");
        }
        jdbc.sql("UPDATE suppliers SET lifecycle_status=?,version=version+1 WHERE id=? AND version=?").params(target,bytes(id),expectedVersion).update();
        if(action.equals("suspend")) offerDependencies.supplierSuspended(id,actor,context(principal),reason.strip());
        audit.recordSupplierChange(actor,context(principal),id,action.toUpperCase(java.util.Locale.ROOT),supplier.values(),snapshot(id),reason.strip());
        return response(id,principal);
    }

    UUID submitAmendment(Jwt principal, UUID id, Long expectedVersion, AmendmentInput input) {
        UUID actor=maker(principal); lockSupplier(id); Row supplier=read(id); requireVersion(supplier,expectedVersion);
        if(!List.of("ACTIVE","SUSPENDED").contains(supplier.status())) throw conflict("Sensitive amendments apply only to active or suspended suppliers.");
        if(input==null) throw new IllegalArgumentException("Sensitive amendment values are required.");
        Integer pending=jdbc.sql("SELECT COUNT(*) FROM supplier_amendments WHERE supplier_id=? AND status='PENDING' FOR UPDATE").param(bytes(id)).query(Integer.class).single();
        if(pending>0) throw conflict("A sensitive supplier amendment is already pending.");
        Map<String,Object> proposed=new LinkedHashMap<>();
        String legal=optionalText(input.legalName(),200,"Legal name"); if(legal!=null) proposed.put("legalName",legal);
        String gstStatus=input.gstRegistrationStatus()==null?null:gstStatus(input.gstRegistrationStatus());
        if(gstStatus!=null) {
            if(gstStatus.equals("UNCONFIGURED")) throw new IllegalArgumentException("An active supplier cannot be amended to unconfigured GST status.");
            proposed.put("gstRegistrationStatus",gstStatus);
        }
        if(input.gstin()!=null) proposed.put("gstin",GstinValidator.normalizeAndValidate(input.gstin()));
        if("UNREGISTERED".equals(gstStatus) && input.gstin()!=null) throw new IllegalArgumentException("GSTIN must be absent for unregistered suppliers.");
        if("REGISTERED".equals(gstStatus) && input.gstin()==null && supplier.gstin()==null) throw new IllegalArgumentException("Registered status requires GSTIN.");
        if(input.registeredAddress()!=null) {
            validateAddress(input.registeredAddress());
            AddressInput a=input.registeredAddress();
            if(!"REGISTERED".equalsIgnoreCase(a.type())) throw new IllegalArgumentException("Sensitive address proposals must use the REGISTERED address type.");
            proposed.put("registeredAddress",Map.of("line1",a.line1().strip(),"line2",a.line2()==null?"":a.line2().strip(),"city",a.city().strip(),"state",a.state().strip(),"postalCode",postal(a.postalCode())));
        }
        if(proposed.isEmpty()) throw new IllegalArgumentException("At least one sensitive field is required.");
        String reason=requiredReason(input.reason());
        UUID amendment=UUID.randomUUID(); String proposedJson=json(proposed);
        jdbc.sql("INSERT INTO supplier_amendments(id,supplier_id,base_version,maker_employee_id,status,proposed_values,reason,created_at) VALUES(?,?,?,?,'PENDING',CAST(? AS JSON),?,?)")
                .params(bytes(amendment),bytes(id),supplier.version(),bytes(actor),proposedJson,reason,Timestamp.from(clock.instant())).update();
        jdbc.sql("INSERT INTO supplier_amendment_history(id,amendment_id,supplier_id,actor_employee_id,action,before_values,after_values,reason,occurred_at) VALUES(?,?,?,?,'SUBMITTED',NULL,CAST(? AS JSON),?,?)")
                .params(bytes(UUID.randomUUID()),bytes(amendment),bytes(id),bytes(actor),proposedJson,reason,Timestamp.from(clock.instant())).update();
        audit.recordSupplierChange(actor,context(principal),id,"AMENDMENT_SUBMITTED",supplier.values(),proposed,reason);
        return amendment;
    }

    SupplierResponse decideAmendment(Jwt principal, UUID id, UUID amendmentId, String decision, String reason) {
        UUID reviewer=recentSuperAdmin(principal); requiredReason(reason); lockSupplier(id); Row supplier=read(id);
        AmendmentData amendment=jdbc.sql("SELECT base_version,maker_employee_id,proposed_values,status,reason FROM supplier_amendments WHERE id=? AND supplier_id=? FOR UPDATE")
                .params(bytes(amendmentId),bytes(id)).query((rs,n)->new AmendmentData(rs.getLong(1),uuid(rs.getBytes(2)),rs.getString(3),rs.getString(4),rs.getString(5)))
                .optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Supplier amendment not found."));
        if(!amendment.status().equals("PENDING") || supplier.version()!=amendment.baseVersion()) throw conflict("Supplier amendment is stale or no longer pending.");
        if(reviewer.equals(amendment.maker())) throw denied();
        String outcome=decision==null?"":decision.strip().toUpperCase(java.util.Locale.ROOT);
        if(!List.of("APPROVED","REJECTED").contains(outcome)) throw new IllegalArgumentException("Decision must be APPROVED or REJECTED.");
        Map<String,Object> proposed=readJson(amendment.proposedValues()); Map<String,Object> before=supplier.values();
        if(outcome.equals("APPROVED")) {
            String missing=activationMissing(id,supplier);
            if(missing!=null) throw conflict("Supplier is not eligible for sensitive amendment approval: "+missing+".");
            String proposedGstin=(String)proposed.get("gstin");
            if(proposedGstin!=null && jdbc.sql("SELECT COUNT(*) FROM suppliers WHERE gstin=? AND id<>?").params(proposedGstin,bytes(id)).query(Integer.class).single()>0)
                throw conflict("GSTIN is already assigned to another supplier.");
            try { applyAmendment(id,supplier,proposed); }
            catch(DataIntegrityViolationException collision) { throw conflict("Sensitive supplier amendment conflicts with existing supplier data."); }
        }
        jdbc.sql("UPDATE supplier_amendments SET status=?,reviewer_employee_id=?,decided_at=?,decision_reason=? WHERE id=? AND status='PENDING'")
                .params(outcome,bytes(reviewer),Timestamp.from(clock.instant()),reason.strip(),bytes(amendmentId)).update();
        jdbc.sql("INSERT INTO supplier_amendment_history(id,amendment_id,supplier_id,actor_employee_id,action,before_values,after_values,reason,occurred_at) VALUES(?,?,?,?,?,CAST(? AS JSON),CAST(? AS JSON),?,?)")
                .params(bytes(UUID.randomUUID()),bytes(amendmentId),bytes(id),bytes(reviewer),outcome,before.isEmpty()?null:json(before),json(proposed),reason.strip(),Timestamp.from(clock.instant())).update();
        audit.recordSupplierChange(reviewer,context(principal),id,"AMENDMENT_"+outcome,before,snapshot(id),reason.strip());
        return response(id,principal);
    }

    void withdrawAmendment(Jwt principal, UUID id, UUID amendmentId, String reason) {
        UUID actor=maker(principal); requiredReason(reason); lockSupplier(id);
        AmendmentData a=jdbc.sql("SELECT base_version,maker_employee_id,proposed_values,status,reason FROM supplier_amendments WHERE id=? AND supplier_id=? FOR UPDATE")
                .params(bytes(amendmentId),bytes(id)).query((rs,n)->new AmendmentData(rs.getLong(1),uuid(rs.getBytes(2)),rs.getString(3),rs.getString(4),rs.getString(5))).optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Supplier amendment not found."));
        if(!actor.equals(a.maker())||!a.status().equals("PENDING")) throw conflict("Only the submitting maker may withdraw a pending amendment.");
        jdbc.sql("UPDATE supplier_amendments SET status='WITHDRAWN',decided_at=?,decision_reason=? WHERE id=?")
                .params(Timestamp.from(clock.instant()),reason.strip(),bytes(amendmentId)).update();
        jdbc.sql("INSERT INTO supplier_amendment_history(id,amendment_id,supplier_id,actor_employee_id,action,before_values,after_values,reason,occurred_at) VALUES(?,?,?,?,'WITHDRAWN',NULL,CAST(? AS JSON),?,?)")
                .params(bytes(UUID.randomUUID()),bytes(amendmentId),bytes(id),bytes(actor),a.proposedValues(),reason.strip(),Timestamp.from(clock.instant())).update();
        audit.recordSupplierChange(actor,context(principal),id,"AMENDMENT_WITHDRAWN",null,readJson(a.proposedValues()),reason.strip());
    }

    List<ApprovalHistory> approvalHistory(Jwt principal,UUID id) {
        maker(principal); read(id);
        return jdbc.sql("SELECT id,submitted_version,maker_employee_id,reviewer_employee_id,decision,reason,occurred_at,snapshot FROM supplier_approval_history WHERE supplier_id=? ORDER BY occurred_at,id")
                .param(bytes(id)).query((rs,n)->new ApprovalHistory(uuid(rs.getBytes(1)),rs.getLong(2),uuid(rs.getBytes(3)),uuid(rs.getBytes(4)),rs.getString(5),rs.getString(6),rs.getTimestamp(7).toInstant(),rs.getString(8))).list();
    }
    List<AmendmentHistory> amendmentHistory(Jwt principal,UUID id) {
        maker(principal); read(id);
        return jdbc.sql("SELECT h.id,h.amendment_id,h.actor_employee_id,h.action,h.before_values,h.after_values,h.reason,h.occurred_at FROM supplier_amendment_history h WHERE h.supplier_id=? ORDER BY h.occurred_at,h.id")
                .param(bytes(id)).query((rs,n)->new AmendmentHistory(uuid(rs.getBytes(1)),uuid(rs.getBytes(2)),uuid(rs.getBytes(3)),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getTimestamp(8).toInstant())).list();
    }

    private void applyAmendment(UUID id,Row current,Map<String,Object> values) {
        String legal=(String)values.getOrDefault("legalName",current.legalName());
        String gst=(String)values.getOrDefault("gstRegistrationStatus",current.gstStatus());
        String gstin=(String)values.getOrDefault("gstin",current.gstin());
        if(gst.equals("REGISTERED")) gstin=GstinValidator.normalizeAndValidate(gstin);
        else if(gst.equals("UNREGISTERED")) gstin=null;
        else throw conflict("An active supplier cannot have unconfigured GST registration status.");
        // Changing GSTIN identifies a different registration/counterparty and must be created as a new supplier.
        if(gst.equals("REGISTERED") && !java.util.Objects.equals(gstin,current.gstin())) throw conflict("A different GST registration is a new supplier counterparty; create a separate supplier record.");
        jdbc.sql("UPDATE suppliers SET legal_name=?,gst_registration_status=?,gstin=?,version=version+1 WHERE id=? AND version=?")
                .params(legal,gst,gstin,bytes(id),current.version()).update();
        if(values.containsKey("registeredAddress")) {
            @SuppressWarnings("unchecked") Map<String,Object> a=(Map<String,Object>)values.get("registeredAddress");
            jdbc.sql("UPDATE supplier_addresses SET active=FALSE,is_default=FALSE,version=version+1 WHERE supplier_id=? AND address_type='REGISTERED' AND active=TRUE")
                    .param(bytes(id)).update();
            jdbc.sql("INSERT INTO supplier_addresses(id,supplier_id,address_type,address_line1,address_line2,city,state,postal_code,country_code,is_default,active) VALUES(?,?,'REGISTERED',?,?, ?,?,?, 'IN',TRUE,TRUE)")
                    .params(bytes(UUID.randomUUID()),bytes(id),a.get("line1"),blankToNull((String)a.get("line2")),a.get("city"),a.get("state"),a.get("postalCode")).update();
        }
    }

    private Map<String,Object> readJson(String value) { try { return json.readValue(value,new tools.jackson.core.type.TypeReference<Map<String,Object>>(){}); } catch(Exception e) { throw new IllegalStateException("Supplier amendment history is invalid.",e); } }
    private static String blankToNull(String x) { return x==null||x.isBlank()?null:x; }

    private String activationMissing(UUID id, Row row) {
        if(row.legalName()==null || row.legalName().isBlank()) return "legal business name";
        if(row.type()==null) return "supplier type";
        if(row.gstStatus().equals("UNCONFIGURED")) return "GST registration status";
        if(row.gstStatus().equals("REGISTERED")) {
            try { GstinValidator.normalizeAndValidate(row.gstin()); } catch(IllegalArgumentException invalid) { return "valid GSTIN"; }
        }
        Integer address=jdbc.sql("SELECT COUNT(*) FROM supplier_addresses WHERE supplier_id=? AND address_type='REGISTERED' AND active=TRUE").param(bytes(id)).query(Integer.class).single();
        if(address==0) return "registered address";
        Integer contact=jdbc.sql("SELECT COUNT(*) FROM supplier_contacts WHERE supplier_id=? AND active=TRUE AND is_primary=TRUE AND (email IS NOT NULL OR phone IS NOT NULL)").param(bytes(id)).query(Integer.class).single();
        if(contact==0) return "usable primary contact";
        return null;
    }

    private SupplierResponse response(UUID id, Jwt principal) {
        Row s=read(id); boolean full=canManage(principal);
        return new SupplierResponse(s.id(),s.code(),s.legalName(),s.tradingName(),s.type(),s.gstStatus(),full?s.gstin():null,
                s.description(),full?s.paymentType():null,full?s.creditDays():null,s.lead(),full?s.minimum():null,
                full?s.notes():null,s.status(),s.createdAt(),s.updatedAt(),s.version(),full?addresses(id):List.of(),full?contacts(id):List.of(),duplicateWarnings(id,s));
    }

    private List<String> duplicateWarnings(UUID id,Row supplier) {
        List<String> warnings=new ArrayList<>();
        if(supplier.legalName()!=null && jdbc.sql("SELECT COUNT(*) FROM suppliers WHERE id<>? AND LOWER(legal_name)=LOWER(?)")
                .params(bytes(id),supplier.legalName()).query(Integer.class).single()>0) warnings.add("A supplier with the same legal business name already exists.");
        Integer matching=jdbc.sql("""
                SELECT COUNT(*) FROM supplier_contacts c JOIN supplier_contacts other ON other.supplier_id<>c.supplier_id AND other.active=TRUE
                WHERE c.supplier_id=? AND c.active=TRUE AND ((c.email IS NOT NULL AND LOWER(c.email)=LOWER(other.email)) OR (c.phone IS NOT NULL AND c.phone=other.phone))
                """).param(bytes(id)).query(Integer.class).single();
        if(matching>0) warnings.add("A contact email or phone number is used by another supplier.");
        return List.copyOf(warnings);
    }
    private static List<String> warnings(boolean duplicateName,boolean duplicateContact) {
        List<String> result=new ArrayList<>();if(duplicateName)result.add("A supplier with the same legal business name already exists.");
        if(duplicateContact)result.add("A contact email or phone number is used by another supplier.");return List.copyOf(result);
    }

    private List<AddressResponse> addresses(UUID id) {
        List<AddressResponse> result=new ArrayList<>(jdbc.sql("SELECT id,address_type,address_line1,address_line2,city,state,postal_code,country_code,is_default,active FROM supplier_addresses WHERE supplier_id=? AND active=TRUE ORDER BY address_type,id")
                .param(bytes(id)).query((rs,n)->new AddressResponse(uuid(rs.getBytes(1)),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getBoolean(9),rs.getBoolean(10))).list());
        if(result.stream().noneMatch(address->address.type().equals("BILLING") && address.defaultAddress())) result.stream().filter(address->address.type().equals("REGISTERED")).findFirst()
                .ifPresent(address->result.add(new AddressResponse(address.id(),"BILLING",address.line1(),address.line2(),address.city(),address.state(),address.postalCode(),address.countryCode(),true,true)));
        return List.copyOf(result);
    }
    private List<ContactResponse> contacts(UUID id) {
        return jdbc.sql("SELECT id,contact_name,designation,email,phone,is_primary,active FROM supplier_contacts WHERE supplier_id=? AND active=TRUE ORDER BY is_primary DESC,contact_name,id")
                .param(bytes(id)).query((rs,n)->new ContactResponse(uuid(rs.getBytes(1)),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getBoolean(6),rs.getBoolean(7))).list();
    }

    private Map<String,Object> snapshot(UUID id) { return read(id).values(); }
    private Map<String,Object> contactValues(UUID id,ContactInput contact) {
        Map<String,Object> value=new LinkedHashMap<>(); value.put("contactId",id.toString());value.put("name",contact.name().strip());
        value.put("designation",optionalText(contact.designation(),120,"Designation"));value.put("email",email(contact.email()));
        value.put("phone",phone(contact.phone()));value.put("primary",Boolean.TRUE.equals(contact.primary()));return value;
    }
    private static Map<String,Object> contactValues(ContactResponse contact) {
        Map<String,Object> value=new LinkedHashMap<>();value.put("contactId",contact.id().toString());value.put("name",contact.name());
        value.put("designation",contact.designation());value.put("email",contact.email());value.put("phone",contact.phone());
        value.put("primary",contact.primary());value.put("active",contact.active());return value;
    }
    private Map<String,Object> addressValues(UUID id,String type,AddressInput address,boolean defaultValue) {
        Map<String,Object> value=new LinkedHashMap<>();value.put("addressId",id.toString());value.put("type",type);
        value.put("line1",address.line1().strip());value.put("line2",optionalText(address.line2(),200,"Address line 2"));
        value.put("city",address.city().strip());value.put("state",address.state().strip());value.put("postalCode",postal(address.postalCode()));
        value.put("countryCode","IN");value.put("default",defaultValue);return value;
    }
    private static Map<String,Object> addressValues(AddressResponse address) {
        Map<String,Object> value=new LinkedHashMap<>();value.put("addressId",address.id().toString());value.put("type",address.type());
        value.put("line1",address.line1());value.put("line2",address.line2());value.put("city",address.city());
        value.put("state",address.state());value.put("postalCode",address.postalCode());value.put("countryCode",address.countryCode());
        value.put("default",address.defaultAddress());value.put("active",address.active());return value;
    }
    private Row read(UUID id) {
        return jdbc.sql("SELECT id,supplier_code,legal_name,trading_name,supplier_type,gst_registration_status,gstin,description,payment_term_type,credit_days,lead_time_days,minimum_order_value,internal_notes,lifecycle_status,created_at,updated_at,version FROM suppliers WHERE id=?")
                .param(bytes(id)).query((rs,n)->new Row(uuid(rs.getBytes(1)),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getString(9),(Integer)rs.getObject(10),(Integer)rs.getObject(11),rs.getBigDecimal(12),rs.getString(13),rs.getString(14),rs.getTimestamp(15).toInstant(),rs.getTimestamp(16).toInstant(),rs.getLong(17))).optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Supplier not found."));
    }
    private void lockSupplier(UUID id) {
        jdbc.sql("SELECT guard_id FROM supplier_catalogue_guard WHERE guard_id=1 FOR UPDATE").query(Integer.class).single();
        jdbc.sql("SELECT id FROM suppliers WHERE id=? FOR UPDATE").param(bytes(id)).query(byte[].class).optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Supplier not found."));
    }
    private String allocateCode() {
        jdbc.sql("SELECT guard_id FROM supplier_catalogue_guard WHERE guard_id=1 FOR UPDATE").query(Integer.class).single();
        int count=jdbc.sql("UPDATE supplier_catalogue_guard SET next_code=next_code+1,version=version+1 WHERE guard_id=1 AND next_code<999999999999999999") .update();
        if(count!=1) throw new IllegalStateException("Supplier code sequence is unavailable or exhausted.");
        String n=jdbc.sql("SELECT CAST(next_code AS CHAR) FROM supplier_catalogue_guard WHERE guard_id=1").query(String.class).single();
        return "SUP-"+"0".repeat(Math.max(0,6-n.length()))+n;
    }
    private UUID maker(Jwt principal) { return authorization.requireCapability(principal,AuthorizationService.GlobalCapability.SUPPLIER_MANAGE); }
    private void authorizeRead(Jwt p) { if(!canManage(p) && !tryCapability(p,AuthorizationService.GlobalCapability.CATALOGUE_READ)) throw denied(); }
    private boolean canManage(Jwt p) { return tryCapability(p,AuthorizationService.GlobalCapability.SUPPLIER_MANAGE); }
    private boolean tryCapability(Jwt p, AuthorizationService.GlobalCapability c) { return authorization.hasCapability(p,c); }
    private UUID recentSuperAdmin(Jwt p) {
        UUID actor=authorization.requireSuperAdminGlobal(p); Long version=p.getClaim("authorization_version"); UUID sid=UUID.fromString(p.getClaimAsString("sid"));
        if(version==null || !sessions.isRecentlyAuthenticated(sid,actor,version,REAUTH_WINDOW)) throw denied(); return actor;
    }
    private String context(Jwt p) {
        return authorization.hasSuperAdminGlobal(p) ? "SUPER_ADMIN:GLOBAL" : "PROCUREMENT_MANAGER:GLOBAL";
    }
    private static void writable(Row r) {
        if(r.status().equals("ARCHIVED")) throw conflict("Archived suppliers are read-only except restoration.");
        if(r.status().equals("PENDING_APPROVAL")) throw conflict("Submitted supplier versions are immutable until the decision is completed.");
    }
    private void requireVersion(Row r,Long v) { if(v==null||r.version()!=v) throw conflict("Supplier changed; reload and retry."); }
    private Submission latestSubmission(UUID id,Long version) { return jdbc.sql("SELECT maker_employee_id,snapshot FROM supplier_approval_history WHERE supplier_id=? AND submitted_version=? AND decision='SUBMITTED' ORDER BY occurred_at DESC,id DESC LIMIT 1 FOR UPDATE").params(bytes(id),version).query((rs,n)->new Submission(uuid(rs.getBytes(1)),rs.getString(2))).optional().orElseThrow(()->conflict("Submitted version was not found.")); }
    private void appendDecision(UUID id,Long version,UUID maker,UUID reviewer,String decision,String reason,String snapshot) { jdbc.sql("INSERT INTO supplier_approval_history(id,supplier_id,submitted_version,maker_employee_id,reviewer_employee_id,decision,reason,occurred_at,snapshot) VALUES(?,?,?,?,?,?,?, ?,CAST(? AS JSON))").params(bytes(UUID.randomUUID()),bytes(id),version,bytes(maker),bytes(reviewer),decision,reason.strip(),Timestamp.from(clock.instant()),snapshot).update(); }
    private String json(Object value) { try { return json.writeValueAsString(value); } catch(Exception e) { throw new IllegalStateException("Unable to serialize supplier approval snapshot.",e); } }
    private static String reason(String x) { return x==null?null:x.strip(); }
    private static String requiredReason(String x) { if(x==null||x.isBlank()||x.strip().length()>2000) throw new IllegalArgumentException("A reason up to 2000 characters is required."); return x.strip(); }
    private static String type(String x) { if(x==null||x.isBlank()) return null; String v=x.strip().toUpperCase(java.util.Locale.ROOT); if(!List.of("MANUFACTURER","DISTRIBUTOR","WHOLESALER","SERVICE_PROVIDER","OTHER").contains(v)) throw new IllegalArgumentException("Unsupported supplier type."); return v; }
    private static String gstStatus(String x) { if(x==null) return "UNCONFIGURED"; String v=x.strip().toUpperCase(java.util.Locale.ROOT); if(!List.of("UNCONFIGURED","REGISTERED","UNREGISTERED").contains(v)) throw new IllegalArgumentException("Unsupported GST registration status."); return v; }
    private static String optionalText(String x,int max,String name) { if(x==null)return null; String v=x.strip(); if(v.isEmpty())return null; if(v.length()>max) throw new IllegalArgumentException(name+" is too long."); return v; }
    private static Integer nonnegative(Integer v,String name) { if(v!=null&&v<0) throw new IllegalArgumentException(name+" cannot be negative."); return v; }
    private static BigDecimal money(BigDecimal v) { if(v==null)return null; if(v.signum()<0||v.scale()>2||v.precision()>19||v.precision()-v.scale()>17) throw new IllegalArgumentException("Minimum order value must fit nonnegative INR DECIMAL(19,2)."); return v.setScale(2,RoundingMode.UNNECESSARY); }
    private static Payment payment(String t,Integer d) { if(t==null||t.isBlank()) { if(d!=null) throw new IllegalArgumentException("Credit days require credit payment terms."); return new Payment(null,null); } String v=t.strip().toUpperCase(java.util.Locale.ROOT); if(v.equals("CREDIT")) { if(d==null||d<=0)throw new IllegalArgumentException("Credit terms require positive credit days."); return new Payment(v,d); } if(!List.of("ADVANCE","IMMEDIATE").contains(v)||d!=null)throw new IllegalArgumentException("Payment terms must be ADVANCE, IMMEDIATE, or CREDIT with positive credit days."); return new Payment(v,null); }
    private static String email(String x) { if(x==null||x.isBlank())return null; String v=x.strip().toLowerCase(java.util.Locale.ROOT); if(v.length()>254||!v.matches("[^ @]+@[^ @]+\\.[^ @]+"))throw new IllegalArgumentException("Contact email is invalid."); return v; }
    private static String phone(String x) { if(x==null||x.isBlank())return null; String v=x.strip(); if(v.length()>32||!v.matches("[+0-9 ()-]{7,32}"))throw new IllegalArgumentException("Contact phone is invalid."); return v; }
    private static String postal(String x) { if(x==null||!x.strip().matches("[0-9]{6}"))throw new IllegalArgumentException("Indian postal code must contain six digits."); return x.strip(); }
    private static void validateContact(ContactInput x) { if(x==null||x.name()==null||x.name().isBlank()||x.name().strip().length()>200)throw new IllegalArgumentException("Contact name is required."); if(email(x.email())==null&&phone(x.phone())==null)throw new IllegalArgumentException("Contact email or phone is required."); }
    private static void validateAddress(AddressInput x) { if(x==null||x.type()==null||x.line1()==null||x.line1().isBlank()||x.line1().length()>200||x.city()==null||x.city().isBlank()||x.city().length()>120||x.state()==null||x.state().isBlank()||x.state().length()>120)throw new IllegalArgumentException("Supplier address fields are invalid."); postal(x.postalCode()); }
    private static String escapeLike(String x) { return x.replace("!","!!").replace("%","!%").replace("_","!_"); }
    private static boolean same(Object a,Object b) { return java.util.Objects.equals(a,b); }
    private static byte[] bytes(UUID id) { return java.nio.ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    private static UUID uuid(byte[] value) { if(value==null)return null;var b=java.nio.ByteBuffer.wrap(value);return new UUID(b.getLong(),b.getLong()); }
    private static AccessDeniedException denied() { return new AccessDeniedException("Supplier action is not authorized."); }
    private static ResponseStatusException conflict(String m) { return new ResponseStatusException(HttpStatus.CONFLICT,m); }

    record SupplierInput(String legalName,String tradingName,String supplierType,String gstRegistrationStatus,String gstin,
                         String description,String paymentTermType,Integer creditDays,Integer leadTimeDays,
                         BigDecimal minimumOrderValue,String internalNotes) { }
    record ContactInput(String name,String designation,String email,String phone,Boolean primary) { }
    record AddressInput(String type,String line1,String line2,String city,String state,String postalCode,Boolean defaultAddress) { }
    record AmendmentInput(String legalName,String gstRegistrationStatus,String gstin,AddressInput registeredAddress,String reason) { }
    record SupplierResponse(UUID id,String supplierCode,String legalName,String tradingName,String supplierType,String gstRegistrationStatus,
                            String gstin,String description,String paymentTermType,Integer creditDays,Integer leadTimeDays,BigDecimal minimumOrderValue,
                            String internalNotes,String lifecycleStatus,java.time.Instant createdAt,java.time.Instant updatedAt,Long version,
                            List<AddressResponse> addresses,List<ContactResponse> contacts,List<String> duplicateWarnings) { }
    record SupplierPage(List<SupplierSummary> content,int page,int size,long totalElements) { }
    record SupplierSummary(UUID id,String supplierCode,String legalName,String tradingName,String supplierType,String gstRegistrationStatus,
                           String gstin,String description,String paymentTermType,Integer creditDays,Integer leadTimeDays,BigDecimal minimumOrderValue,
                           String internalNotes,String lifecycleStatus,Long version,List<String> duplicateWarnings) { }
    record ApprovalHistory(UUID id,long submittedVersion,UUID makerId,UUID reviewerId,String decision,String reason,java.time.Instant occurredAt,String snapshot) { }
    record AmendmentHistory(UUID id,UUID amendmentId,UUID actorId,String action,String beforeValues,String afterValues,String reason,java.time.Instant occurredAt) { }
    record AddressResponse(UUID id,String type,String line1,String line2,String city,String state,String postalCode,String countryCode,boolean defaultAddress,boolean active) { }
    record ContactResponse(UUID id,String name,String designation,String email,String phone,boolean primary,boolean active) { }
    private record Payment(String type,Integer days) { }
    private record Submission(UUID maker,String snapshot) { }
    private record AmendmentData(long baseVersion,UUID maker,String proposedValues,String status,String reason) { }
    private record Row(UUID id,String code,String legalName,String tradingName,String type,String gstStatus,String gstin,String description,
                       String paymentType,Integer creditDays,Integer lead,BigDecimal minimum,String notes,String status,
                       java.time.Instant createdAt,java.time.Instant updatedAt,Long version) {
        Map<String,Object> values() { Map<String,Object> m=new LinkedHashMap<>();m.put("supplierCode",code);m.put("legalName",legalName);m.put("tradingName",tradingName);m.put("supplierType",type);m.put("gstRegistrationStatus",gstStatus);m.put("gstin",gstin);m.put("description",description);m.put("paymentTermType",paymentType);m.put("creditDays",creditDays);m.put("leadTimeDays",lead);m.put("minimumOrderValue",minimum==null?null:minimum.toPlainString());m.put("internalNotes",notes);m.put("lifecycleStatus",status);m.put("version",version);return m; }
    }
}
