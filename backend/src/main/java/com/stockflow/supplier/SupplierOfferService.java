package com.stockflow.supplier;

import com.stockflow.catalogue.QuantityClassification;
import com.stockflow.catalogue.QuantityRules;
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

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Supplier-product commercial terms. Lock order: product, supplier guard, supplier, offer, quotation. */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class SupplierOfferService {
    private final JdbcClient jdbc;
    private final AuthorizationService authorization;
    private final BusinessAuditService audit;
    private final Clock clock;

    public SupplierOfferService(JdbcClient jdbc, AuthorizationService authorization, BusinessAuditService audit, Clock clock) {
        this.jdbc=jdbc; this.authorization=authorization; this.audit=audit; this.clock=clock;
    }

    OfferResponse create(Jwt principal, CreateOfferInput input) {
        UUID actor=manager(principal); String context=context(principal);
        if(input==null) throw new IllegalArgumentException("Supplier offer details are required.");
        ProductRow product=lockProduct(input.productId()); SupplierRow supplier=lockSupplier(input.supplierId());
        String unit=unitCode(input.purchaseUnitCode()); Conversion conversion=conversion(product,unit,false);
        BigDecimal minimum=quantity(input.minimumOrderQuantity(),unit,"Minimum order quantity");
        BigDecimal increment=quantity(input.orderIncrement(),unit,"Order increment");
        Integer lead=nonnegative(input.leadTimeDays(),"Lead time");
        String code=optionalText(input.supplierProductCode(),100,"Supplier product code");
        String description=optionalText(input.supplierProductDescription(),1000,"Supplier product description");
        UUID id=UUID.randomUUID();
        try {
            jdbc.sql("INSERT INTO supplier_offers(id,supplier_id,product_id,purchase_unit_code,conversion_id,conversion_version,conversion_factor_snapshot,supplier_product_code,supplier_product_description,minimum_order_quantity,order_increment,lead_time_days,lifecycle_status) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,'INACTIVE')")
                    .params(bytes(id),bytes(supplier.id()),bytes(product.id()),unit,bytesOrNull(conversion.id()),conversion.version(),conversion.factor(),code,description,minimum,increment,lead).update();
        } catch(DataIntegrityViolationException duplicate) { throw conflict("An offer already exists for this supplier, product and purchase unit."); }
        Map<String,Object> after=values(id);
        audit.recordSupplierOfferChange(actor,context,id,"OFFER_CREATED",null,after,null);
        return response(id);
    }

    OfferResponse get(Jwt principal, UUID id) {
        OfferRow row=read(id);
        readAuthorization(principal,row);
        return response(id);
    }

    OfferPage search(Jwt principal, String query, UUID supplierId, UUID productId, String lifecycleStatus, Integer page, Integer size) {
        boolean manager=canManage(principal), auditor=canReadCommercial(principal);
        if(!manager && !auditor && !authorization.hasCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_READ)) throw denied();
        int p=page==null?0:page, s=size==null?25:size;
        if(p<0 || s<1 || s>100) throw new IllegalArgumentException("Page must be nonnegative and size must be between 1 and 100.");
        String status=lifecycleStatus==null?null:offerStatus(lifecycleStatus);
        StringBuilder where=new StringBuilder(" WHERE 1=1"); Map<String,Object> args=new LinkedHashMap<>();
        if(query!=null&&!query.isBlank()) {
            if(query.length()>200) throw new IllegalArgumentException("Offer search text must not exceed 200 characters.");
            String normalized="%"+query.strip().toLowerCase(java.util.Locale.ROOT).replace("!","!!").replace("%","!%").replace("_","!_")+"%";
            where.append(" AND (LOWER(o.supplier_product_code) LIKE :query ESCAPE '!' OR LOWER(o.supplier_product_description) LIKE :query ESCAPE '!' OR LOWER(s.supplier_code) LIKE :query ESCAPE '!' OR LOWER(s.legal_name) LIKE :query ESCAPE '!' OR LOWER(p.sku) LIKE :query ESCAPE '!' OR LOWER(p.product_name) LIKE :query ESCAPE '!')");
            args.put("query",normalized);
        }
        if(supplierId!=null){where.append(" AND o.supplier_id=:supplier");args.put("supplier",bytes(supplierId));}
        if(productId!=null){where.append(" AND o.product_id=:product");args.put("product",bytes(productId));}
        if(status!=null){where.append(" AND o.lifecycle_status=:status");args.put("status",status);}
        if(!manager){where.append(" AND o.lifecycle_status='ACTIVE' AND s.lifecycle_status='ACTIVE' AND p.lifecycle_status='ACTIVE'");}
        long total=jdbc.sql("SELECT COUNT(*) FROM supplier_offers o JOIN suppliers s ON s.id=o.supplier_id JOIN products p ON p.id=o.product_id"+where).params(args).query(Long.class).single();
        args.put("limit",s); args.put("offset",(long)p*s);
        List<OfferResponse> content=jdbc.sql("SELECT o.id FROM supplier_offers o JOIN suppliers s ON s.id=o.supplier_id JOIN products p ON p.id=o.product_id"+where+" ORDER BY o.updated_at DESC,o.id LIMIT :limit OFFSET :offset")
                .params(args).query((rs,n)->response(uuid(rs.getBytes(1)))).list();
        return new OfferPage(content,p,s,total);
    }

    OfferResponse update(Jwt principal,UUID id,UpdateOfferInput input) {
        UUID actor=manager(principal); String context=context(principal); requiredReason(input==null?null:input.reason());
        OfferRow existing=read(id); ProductRow product=lockProduct(existing.productId()); SupplierRow supplier=lockSupplier(existing.supplierId()); OfferRow old=lockOffer(id);
        requireVersion(old,input.expectedVersion());
        String unit=unitCode(input.purchaseUnitCode());
        Conversion conversion=conversion(product,unit,old.status().equals("ACTIVE"));
        BigDecimal minimum=quantity(input.minimumOrderQuantity(),unit,"Minimum order quantity");
        BigDecimal increment=quantity(input.orderIncrement(),unit,"Order increment");
        Integer lead=nonnegative(input.leadTimeDays(),"Lead time");
        String code=optionalText(input.supplierProductCode(),100,"Supplier product code");
        String description=optionalText(input.supplierProductDescription(),1000,"Supplier product description");
        if(old.status().equals("ACTIVE")) {
            OfferRow candidate=new OfferRow(old.id(),old.supplierId(),old.productId(),unit,conversion.id(),conversion.version(),conversion.factor(),code,description,minimum,increment,lead,old.status(),old.currentQuoteId(),old.createdAt(),old.updatedAt(),old.version());
            validateOfferEligibility(supplier,product,candidate,true);
        }
        Map<String,Object> before=values(id);
        try {
            jdbc.sql("UPDATE supplier_offers SET purchase_unit_code=?,conversion_id=?,conversion_version=?,conversion_factor_snapshot=?,supplier_product_code=?,supplier_product_description=?,minimum_order_quantity=?,order_increment=?,lead_time_days=?,version=version+1,lifecycle_reason=? WHERE id=? AND version=?")
                    .params(unit,bytesOrNull(conversion.id()),conversion.version(),conversion.factor(),code,description,minimum,increment,lead,input.reason().strip(),bytes(id),old.version()).update();
        } catch(DataIntegrityViolationException collision) { throw conflict("An offer already exists for this supplier, product and purchase unit."); }
        if(!old.purchaseUnit().equals(unit) || !equalNullable(old.conversionId(),conversion.id())
                || !equalNullable(old.conversionVersion(),conversion.version()) || old.factor().compareTo(conversion.factor())!=0) {
            invalidatePreference(old.productId(),id,actor,context,"OFFER_CONVERSION_REVALIDATED","Offer conversion was explicitly revalidated; select the offer again after recording a matching quotation.");
        }
        Map<String,Object> after=values(id);
        audit.recordSupplierOfferChange(actor,context,id,"OFFER_UPDATED",before,after,input.reason().strip());
        return response(id);
    }

    OfferResponse activate(Jwt principal,UUID id,VersionedReason command) {
        UUID actor=manager(principal); String context=context(principal); requiredReason(command==null?null:command.reason());
        lockCategoryHierarchy();
        OfferRow existing=read(id); ProductRow product=lockProduct(existing.productId()); SupplierRow supplier=lockSupplier(existing.supplierId()); OfferRow old=lockOffer(id);
        requireVersion(old,command.expectedVersion());
        if(old.status().equals("ACTIVE")) return response(id);
        validateOfferEligibility(supplier,product,old,true);
        Map<String,Object> before=values(id);
        jdbc.sql("UPDATE supplier_offers SET lifecycle_status='ACTIVE',lifecycle_reason=?,version=version+1 WHERE id=? AND version=?")
                .params(command.reason().strip(),bytes(id),old.version()).update();
        Map<String,Object> after=values(id);
        audit.recordSupplierOfferChange(actor,context,id,"OFFER_ACTIVATED",before,after,command.reason().strip());
        return response(id);
    }

    OfferResponse deactivate(Jwt principal,UUID id,VersionedReason command) {
        UUID actor=manager(principal); String context=context(principal); requiredReason(command==null?null:command.reason());
        OfferRow existing=read(id); ProductRow product=lockProduct(existing.productId()); lockSupplier(existing.supplierId()); OfferRow old=lockOffer(id);
        requireVersion(old,command.expectedVersion());
        if(old.status().equals("INACTIVE")) return response(id);
        Map<String,Object> before=values(id);
        jdbc.sql("UPDATE supplier_offers SET lifecycle_status='INACTIVE',lifecycle_reason=?,version=version+1 WHERE id=? AND version=?")
                .params(command.reason().strip(),bytes(id),old.version()).update();
        invalidatePreference(old.productId(),id,actor,context,"OFFER_DEACTIVATED",command.reason().strip());
        Map<String,Object> after=values(id);
        audit.recordSupplierOfferChange(actor,context,id,"OFFER_DEACTIVATED",before,after,command.reason().strip());
        return response(id);
    }

    QuotationResponse replaceQuotation(Jwt principal,UUID id,QuotationInput input) {
        UUID actor=manager(principal); String context=context(principal); requiredReason(input==null?null:input.reason());
        OfferRow existing=read(id); ProductRow product=lockProduct(existing.productId()); lockSupplier(existing.supplierId()); OfferRow offer=lockOffer(id);
        requireVersion(offer,input.expectedOfferVersion());
        BigDecimal price=money(input.pricePerPurchaseUnit(),"Quoted price");
        if(price.signum()<=0) throw new IllegalArgumentException("Quoted price must be positive.");
        String basis=priceBasis(input.priceBasis());
        String reference=optionalText(input.supplierReference(),120,"Supplier quotation reference");
        String notes=optionalText(input.commercialNotes(),2000,"Commercial notes");
        Instant now=clock.instant(), expiry=input.expiresAt();
        if(expiry!=null && !expiry.isAfter(now)) throw new IllegalArgumentException("Quotation expiry must be later than its effective start.");
        Map<String,Object> before=values(id);
        UUID previous=offer.currentQuoteId();
        if(previous!=null) {
            QuoteRow current=lockQuote(id,previous);
            before.put("currentQuotation",quoteValues(current));
            if(current.expiresAt()!=null && !current.expiresAt().isAfter(now)) invalidatePreference(offer.productId(),id,actor,context,"PREFERRED_QUOTATION_EXPIRED","The selected quotation expired before replacement.");
            jdbc.sql("UPDATE supplier_quotations SET quotation_status='SUPERSEDED',effective_to=? WHERE id=? AND offer_id=? AND quotation_status='CURRENT'")
                    .params(Timestamp.from(now),bytes(previous),bytes(id)).update();
        }
        UUID quoteId=UUID.randomUUID(); long quoteVersion=jdbc.sql("SELECT COALESCE(MAX(quotation_version),0)+1 FROM supplier_quotations WHERE offer_id=?").param(bytes(id)).query(Long.class).single();
        jdbc.sql("INSERT INTO supplier_quotations(id,offer_id,quotation_version,supplier_reference,price_per_purchase_unit,currency,price_basis,purchase_unit_snapshot,conversion_id_snapshot,conversion_version_snapshot,conversion_factor_snapshot,effective_from,expires_at,quotation_status,commercial_notes,change_reason,created_by,created_at) VALUES(?,?,?,?,?,'INR',?,?,?,?,?,?,?,'CURRENT',?,?,?,?)")
                .params(bytes(quoteId),bytes(id),quoteVersion,reference,price,basis,offer.purchaseUnit(),bytesOrNull(offer.conversionId()),offer.conversionVersion(),offer.factor(),Timestamp.from(now),expiry==null?null:Timestamp.from(expiry),notes,input.reason().strip(),bytes(actor),Timestamp.from(now)).update();
        jdbc.sql("UPDATE supplier_offers SET current_quotation_id=?,version=version+1 WHERE id=? AND version=?")
                .params(bytes(quoteId),bytes(id),offer.version()).update();
        Map<String,Object> after=values(id); after.put("currentQuotation",quoteValues(quoteRow(id,quoteId)));
        audit.recordSupplierOfferChange(actor,context,id,previous==null?"QUOTATION_CREATED":"QUOTATION_REPLACED",before,after,input.reason().strip());
        return quote(id,quoteId);
    }

    QuotationResponse withdrawQuotation(Jwt principal,UUID id,VersionedReason command) {
        UUID actor=manager(principal); String context=context(principal); requiredReason(command==null?null:command.reason());
        OfferRow existing=read(id); ProductRow product=lockProduct(existing.productId()); lockSupplier(existing.supplierId()); OfferRow offer=lockOffer(id);
        requireVersion(offer,command.expectedVersion());
        if(offer.currentQuoteId()==null) throw conflict("There is no current quotation to withdraw.");
        QuoteRow old=lockQuote(id,offer.currentQuoteId()); Map<String,Object> before=quoteValues(old);
        Instant now=clock.instant(); jdbc.sql("UPDATE supplier_quotations SET quotation_status='WITHDRAWN',effective_to=? WHERE id=? AND quotation_status='CURRENT'")
                .params(Timestamp.from(now),bytes(old.id())).update();
        jdbc.sql("UPDATE supplier_offers SET current_quotation_id=NULL,version=version+1 WHERE id=? AND version=?")
                .params(bytes(id),offer.version()).update();
        invalidatePreference(offer.productId(),id,actor,context,"PREFERRED_QUOTATION_WITHDRAWN",command.reason().strip());
        Map<String,Object> after=quoteValues(lockQuote(id,old.id())); after.put("quotationStatus","WITHDRAWN");
        audit.recordSupplierOfferChange(actor,context,id,"QUOTATION_WITHDRAWN",before,after,command.reason().strip());
        return quote(id,old.id());
    }

    QuotationResponse currentQuotation(Jwt principal,UUID id) {
        OfferRow offer=read(id); readAuthorization(principal,offer);
        if(offer.currentQuoteId()==null) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Current quotation not found.");
        return quote(id,offer.currentQuoteId());
    }

    List<QuotationResponse> quotationHistory(Jwt principal,UUID id) {
        OfferRow offer=read(id); readAuthorization(principal,offer);
        List<UUID> ids=jdbc.sql("SELECT id FROM supplier_quotations WHERE offer_id=? ORDER BY quotation_version DESC").param(bytes(id))
                .query((rs,n)->uuid(rs.getBytes(1))).list();
        return ids.stream().map(quoteId->quote(id,quoteId)).toList();
    }

    OfferEligibility evaluate(Jwt principal,UUID id,BigDecimal requiredBaseQuantity) {
        OfferRow offer=read(id); readAuthorization(principal,offer);
        return evaluate(offer,requiredBaseQuantity);
    }

    /** Used by purchase-order creation/submission to reuse the supplier offer's live eligibility checks. */
    public boolean isEligibleForPurchase(Jwt principal,UUID id,BigDecimal requiredBaseQuantity) {
        return evaluate(principal,id,requiredBaseQuantity).eligible();
    }

    PurchaseRecommendation recommend(Jwt principal,UUID id,BigDecimal requiredBaseQuantity) {
        OfferRow offer=read(id); readAuthorization(principal,offer);
        OfferEligibility eligibility=evaluate(offer,requiredBaseQuantity);
        if(!eligibility.eligible()) throw conflict("Offer is not eligible: "+eligibility.blockers().getFirst().code()+".");
        ProductRow product=product(offer.productId());
        UnitRow base=unit(product.baseUnit(),true); UnitRow purchase=unit(offer.purchaseUnit(),true);
        var result=PurchaseQuantityCalculator.calculate(requiredBaseQuantity,offer.factor(),offer.minimum(),offer.increment(),base.classification(),purchase.classification());
        return new PurchaseRecommendation(result.requiredBaseQuantity().toPlainString(),result.recommendedPurchaseQuantity().toPlainString(),offer.purchaseUnit(),offer.factor().toPlainString(),result.resultingBaseQuantity().toPlainString(),result.additionalBaseQuantity().toPlainString());
    }

    PreferredOfferResponse setPreferred(Jwt principal,UUID productId,PreferredInput input) {
        UUID actor=manager(principal); String context=context(principal); requiredReason(input==null?null:input.reason());
        lockCategoryHierarchy();
        ProductRow product=lockProduct(productId); SupplierRow supplier=lockSupplierForOffer(input.offerId()); OfferRow offer=lockOffer(input.offerId());
        if(!offer.productId().equals(productId)) throw conflict("Preferred offer must belong to the selected product.");
        OfferEligibility evaluation=evaluate(offer,null);
        if(!evaluation.eligible()) throw conflict("Offer cannot be preferred: "+evaluation.blockers().getFirst().code()+".");
        PreferredRow old=preferred(productId,true);
        long current=old==null?0:old.version(); if(input.expectedSelectionVersion()!=current) throw conflict("Preferred offer selection changed; reload and retry.");
        Instant now=clock.instant(); String action=old==null?"SELECTED":"REPLACED";
        jdbc.sql("INSERT INTO product_preferred_offers(product_id,offer_id,active,selection_version,selected_by,selected_at,reason) VALUES(?,?,TRUE,1,?,?,?) ON DUPLICATE KEY UPDATE offer_id=VALUES(offer_id),active=TRUE,selection_version=selection_version+1,selected_by=VALUES(selected_by),selected_at=VALUES(selected_at),reason=VALUES(reason),invalidated_at=NULL,invalidation_reason=NULL")
                .params(bytes(productId),bytes(offer.id()),bytes(actor),Timestamp.from(now),input.reason().strip()).update();
        jdbc.sql("INSERT INTO product_preferred_offer_history(id,product_id,previous_offer_id,new_offer_id,actor_employee_id,action,reason,occurred_at) VALUES(?,?,?,?,?,?,?,?)")
                .params(bytes(UUID.randomUUID()),bytes(productId),old==null?null:bytes(old.offerId()),bytes(offer.id()),bytes(actor),action,input.reason().strip(),Timestamp.from(now)).update();
        Map<String,Object> before=old==null?null:preferredValues(old); Map<String,Object> after=Map.of("offerId",offer.id().toString(),"active",true,"selectionVersion",current+1);
        audit.recordPreferredOfferChange(actor,context,productId,action,before,after,input.reason().strip());
        return preferredResponse(productId);
    }

    PreferredOfferResponse removePreferred(Jwt principal,UUID productId,VersionedReason command) {
        UUID actor=manager(principal); String context=context(principal); requiredReason(command==null?null:command.reason());
        lockProduct(productId); PreferredRow old=preferred(productId,true);
        if(old==null || !old.active()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Preferred offer selection not found.");
        if(old.version()!=command.expectedVersion()) throw conflict("Preferred offer selection changed; reload and retry.");
        invalidatePreference(productId,old.offerId(),actor,context,"REMOVED",command.reason().strip());
        return preferredResponse(productId);
    }

    PreferredOfferResponse preferred(Jwt principal,UUID productId) {
        boolean manager=canManage(principal);
        if(!manager && !canReadCommercial(principal) && !authorization.hasCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_READ)) throw denied();
        return preferredResponse(productId,manager);
    }

    private PreferredOfferResponse preferredResponse(UUID productId) { return preferredResponse(productId,true); }
    private PreferredOfferResponse preferredResponse(UUID productId,boolean manager) {
        PreferredRow pref=preferred(productId,false);
        if(pref==null) return new PreferredOfferResponse(productId,null,false,false,false,null,null,0L,null);
        OfferRow offer=read(pref.offerId()); OfferEligibility evaluation=evaluate(offer,null);
        boolean effective=pref.active() && evaluation.eligible();
        String blocker=effective?null:!pref.active()?pref.invalidationReason():evaluation.blockers().isEmpty()?"PREFERRED_OFFER_INVALIDATED":evaluation.blockers().getFirst().code();
        return new PreferredOfferResponse(productId,pref.offerId(),true,pref.active(),effective,blocker,pref.selectedAt(),pref.version(),manager||effective?response(offer.id()):null);
    }

    private OfferEligibility evaluate(OfferRow offer,BigDecimal requiredBaseQuantity) {
        List<EligibilityBlocker> blockers=new ArrayList<>(); ProductRow product=product(offer.productId()); SupplierRow supplier=supplier(offer.supplierId());
        if(!supplier.status().equals("ACTIVE")) blockers.add(blocker("SUPPLIER_NOT_ACTIVE","Supplier is not active."));
        if(supplier.paymentType()==null || (supplier.paymentType().equals("CREDIT") && (supplier.creditDays()==null || supplier.creditDays()<=0))) blockers.add(blocker("SUPPLIER_PAYMENT_TERMS_MISSING","Supplier payment terms are not configured."));
        if(!product.status().equals("ACTIVE")) blockers.add(blocker("PRODUCT_NOT_ACTIVE","Product is not active."));
        if(!categoryEligible(product.categoryId())) blockers.add(blocker("PRODUCT_CATEGORY_INELIGIBLE","Product category ancestry is not eligible."));
        if(!offer.status().equals("ACTIVE")) blockers.add(blocker("OFFER_NOT_ACTIVE","Supplier offer is inactive."));
        if(!conversionCurrent(product,offer)) blockers.add(blocker("PURCHASE_CONVERSION_STALE","Purchase unit conversion is missing, disabled or has changed."));
        if(product.taxTreatment().equals("UNCONFIGURED")) blockers.add(blocker("PRODUCT_TAX_UNCONFIGURED","Product tax configuration is not ready."));
        QuoteRow quote=offer.currentQuoteId()==null?null:quoteRow(offer.id(),offer.currentQuoteId());
        Instant now=clock.instant();
        if(quote==null) blockers.add(blocker("CURRENT_QUOTATION_MISSING","Offer has no current quotation."));
        else if(!quote.effectiveFrom().isAfter(now) && (quote.expiresAt()==null || quote.expiresAt().isAfter(now))) {
            if(!quote.purchaseUnit().equals(offer.purchaseUnit()) || !quote.factor().equals(offer.factor()) || !equalNullable(quote.conversionId(),offer.conversionId()) || !equalNullable(quote.conversionVersion(),offer.conversionVersion())) blockers.add(blocker("QUOTATION_CONVERSION_STALE","Current quotation snapshots a different purchase conversion."));
        } else blockers.add(blocker("CURRENT_QUOTATION_EXPIRED","Current quotation is not currently valid."));
        if(requiredBaseQuantity!=null) {
            try {
                UnitRow base=unit(product.baseUnit(),true), purchase=unit(offer.purchaseUnit(),true);
                var recommendation=PurchaseQuantityCalculator.calculate(requiredBaseQuantity,offer.factor(),offer.minimum(),offer.increment(),base.classification(),purchase.classification());
                if(recommendation==null) throw new IllegalStateException();
            } catch(RuntimeException invalid) { blockers.add(blocker("REQUESTED_QUANTITY_INVALID","Requested quantity cannot be represented using the offer MOQ and increment.")); }
        }
        return new OfferEligibility(offer.id(),blockers.isEmpty(),blockers,offer.purchaseUnit(),offer.factor().toPlainString(),offer.minimum().toPlainString(),offer.increment().toPlainString(),offer.lead()==null?supplier.lead():offer.lead());
    }

    private void validateOfferEligibility(SupplierRow supplier,ProductRow product,OfferRow offer,boolean activation) {
        if(!supplier.status().equals("ACTIVE")) throw conflict("Supplier must be active before an offer can be activated.");
        if(!product.status().equals("ACTIVE")) throw conflict("Product must be active before an offer can be activated.");
        if(!categoryEligible(product.categoryId())) throw conflict("Product category ancestry must be active before offer activation.");
        if(!conversionCurrent(product,offer)) throw conflict("Offer conversion is stale or disabled; update the offer to revalidate its purchase unit.");
        unit(offer.purchaseUnit(),true);
        quantity(offer.minimum(),offer.purchaseUnit(),"Minimum order quantity"); quantity(offer.increment(),offer.purchaseUnit(),"Order increment");
    }

    private Conversion conversion(ProductRow product,String purchaseUnit,boolean mustBeEnabled) {
        if(product.baseUnit()==null) throw conflict("Product base unit must be configured before an offer is created.");
        if(product.baseUnit().equals(purchaseUnit)) return new Conversion(null,null,BigDecimal.ONE);
        Conversion row=jdbc.sql("SELECT id,conversion_factor,enabled,version FROM product_unit_conversions WHERE product_id=? AND alternative_unit_code=? FOR UPDATE")
                .params(bytes(product.id()),purchaseUnit).query((rs,n)->new Conversion(uuid(rs.getBytes(1)),rs.getLong(4),rs.getBigDecimal(2),rs.getBoolean(3))).optional().orElseThrow(()->conflict("Purchase unit has no product-specific conversion definition."));
        if(mustBeEnabled && !row.enabled()) throw conflict("Product conversion is disabled.");
        return row;
    }

    private boolean conversionCurrent(ProductRow product,OfferRow offer) {
        if(product.baseUnit()==null) return false;
        if(product.baseUnit().equals(offer.purchaseUnit())) return offer.conversionId()==null && offer.conversionVersion()==null && offer.factor().compareTo(BigDecimal.ONE)==0;
        Conversion current=jdbc.sql("SELECT id,conversion_factor,enabled,version FROM product_unit_conversions WHERE product_id=? AND alternative_unit_code=?")
                .params(bytes(product.id()),offer.purchaseUnit()).query((rs,n)->new Conversion(uuid(rs.getBytes(1)),rs.getLong(4),rs.getBigDecimal(2),rs.getBoolean(3))).optional().orElse(null);
        return current!=null && current.enabled() && current.id().equals(offer.conversionId()) && current.version().equals(offer.conversionVersion()) && current.factor().compareTo(offer.factor())==0;
    }

    private boolean categoryEligible(UUID categoryId) {
        if(categoryId==null) return false;
        Integer count=jdbc.sql("WITH RECURSIVE ancestors AS (SELECT id,parent_id,lifecycle_status,0 depth FROM categories WHERE id=? UNION ALL SELECT c.id,c.parent_id,c.lifecycle_status,a.depth+1 FROM categories c JOIN ancestors a ON c.id=a.parent_id WHERE a.depth<64) SELECT COUNT(*) FROM ancestors WHERE lifecycle_status<>'ACTIVE'")
                .param(bytes(categoryId)).query(Integer.class).single();
        Integer total=jdbc.sql("WITH RECURSIVE ancestors AS (SELECT id,parent_id,0 depth FROM categories WHERE id=? UNION ALL SELECT c.id,c.parent_id,a.depth+1 FROM categories c JOIN ancestors a ON c.id=a.parent_id WHERE a.depth<64) SELECT COUNT(*) FROM ancestors")
                .param(bytes(categoryId)).query(Integer.class).single();
        return total>0 && count==0;
    }

    private void lockCategoryHierarchy() { jdbc.sql("SELECT guard_id FROM category_hierarchy_guard WHERE guard_id=1 FOR UPDATE").query(Integer.class).single(); }
    private ProductRow lockProduct(UUID id) {
        if(id==null) throw new IllegalArgumentException("Product is required.");
        return jdbc.sql("SELECT id,sku,product_name,category_id,base_unit_code,lifecycle_status,tax_treatment,version FROM products WHERE id=? FOR UPDATE")
                .param(bytes(id)).query(SupplierOfferService::productRow).optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Product not found."));
    }
    private ProductRow product(UUID id) { return jdbc.sql("SELECT id,sku,product_name,category_id,base_unit_code,lifecycle_status,tax_treatment,version FROM products WHERE id=?").param(bytes(id)).query(SupplierOfferService::productRow).optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Product not found.")); }
    private SupplierRow lockSupplier(UUID id) {
        jdbc.sql("SELECT guard_id FROM supplier_catalogue_guard WHERE guard_id=1 FOR UPDATE").query(Integer.class).single();
        return jdbc.sql("SELECT id,supplier_code,legal_name,payment_term_type,credit_days,lead_time_days,lifecycle_status,version FROM suppliers WHERE id=? FOR UPDATE")
                .param(bytes(id)).query(SupplierOfferService::supplierRow).optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Supplier not found."));
    }
    private SupplierRow lockSupplierForOffer(UUID offerId) { return lockSupplier(read(offerId).supplierId()); }
    private SupplierRow supplier(UUID id) { return jdbc.sql("SELECT id,supplier_code,legal_name,payment_term_type,credit_days,lead_time_days,lifecycle_status,version FROM suppliers WHERE id=?").param(bytes(id)).query(SupplierOfferService::supplierRow).optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Supplier not found.")); }
    private OfferRow lockOffer(UUID id) { return jdbc.sql(offerSelect()+" WHERE o.id=? FOR UPDATE").param(bytes(id)).query(SupplierOfferService::offerRow).optional().orElseThrow(SupplierOfferService::notFound); }
    private OfferRow read(UUID id) { if(id==null) throw notFound(); return jdbc.sql(offerSelect()+" WHERE o.id=?").param(bytes(id)).query(SupplierOfferService::offerRow).optional().orElseThrow(SupplierOfferService::notFound); }
    private static String offerSelect() { return "SELECT o.id,o.supplier_id,o.product_id,o.purchase_unit_code,o.conversion_id,o.conversion_version,o.conversion_factor_snapshot,o.supplier_product_code,o.supplier_product_description,o.minimum_order_quantity,o.order_increment,o.lead_time_days,o.lifecycle_status,o.current_quotation_id,o.created_at,o.updated_at,o.version FROM supplier_offers o"; }
    private QuoteRow lockQuote(UUID offer,UUID id) { return jdbc.sql("SELECT id,offer_id,quotation_version,supplier_reference,price_per_purchase_unit,price_basis,purchase_unit_snapshot,conversion_id_snapshot,conversion_version_snapshot,conversion_factor_snapshot,effective_from,expires_at,effective_to,quotation_status,commercial_notes,change_reason,created_by,created_at FROM supplier_quotations WHERE offer_id=? AND id=? FOR UPDATE").params(bytes(offer),bytes(id)).query(SupplierOfferService::quoteRow).optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Quotation not found.")); }
    private QuoteRow quoteRow(UUID offer,UUID id) { return jdbc.sql("SELECT id,offer_id,quotation_version,supplier_reference,price_per_purchase_unit,price_basis,purchase_unit_snapshot,conversion_id_snapshot,conversion_version_snapshot,conversion_factor_snapshot,effective_from,expires_at,effective_to,quotation_status,commercial_notes,change_reason,created_by,created_at FROM supplier_quotations WHERE offer_id=? AND id=?").params(bytes(offer),bytes(id)).query(SupplierOfferService::quoteRow).optional().orElse(null); }

    private OfferResponse response(UUID id) { return response(read(id)); }
    private OfferResponse response(OfferRow o) {
        SupplierRow s=supplier(o.supplierId()); ProductRow p=product(o.productId());
        return new OfferResponse(o.id(),o.supplierId(),s.code(),s.name(),o.productId(),p.sku(),p.name(),o.purchaseUnit(),o.conversionId(),o.conversionVersion(),o.factor().toPlainString(),o.code(),o.description(),o.minimum().toPlainString(),o.increment().toPlainString(),o.lead(),o.lead()==null?s.lead():o.lead(),o.status(),o.currentQuoteId(),o.createdAt(),o.updatedAt(),o.version());
    }
    private QuotationResponse quote(UUID offer,UUID quoteId) { QuoteRow q=quoteRow(offer,quoteId); if(q==null) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Quotation not found."); return new QuotationResponse(q.id(),q.offerId(),q.version(),q.reference(),q.price().toPlainString(),"INR",q.basis(),q.purchaseUnit(),q.conversionId(),q.conversionVersion(),q.factor().toPlainString(),q.effectiveFrom(),q.expiresAt(),q.effectiveTo(),q.status(),q.expiresAt()!=null&&!q.expiresAt().isAfter(clock.instant()),q.notes(),q.reason(),q.actor(),q.createdAt()); }

    private Map<String,Object> values(UUID id) { OfferRow o=read(id); Map<String,Object> m=new LinkedHashMap<>();m.put("offerId",o.id().toString());m.put("supplierId",o.supplierId().toString());m.put("productId",o.productId().toString());m.put("purchaseUnit",o.purchaseUnit());m.put("conversionId",o.conversionId()==null?null:o.conversionId().toString());m.put("conversionVersion",o.conversionVersion());m.put("conversionFactor",o.factor().toPlainString());m.put("supplierProductCode",o.code());m.put("supplierProductDescription",o.description());m.put("minimumOrderQuantity",o.minimum().toPlainString());m.put("orderIncrement",o.increment().toPlainString());m.put("leadTimeDays",o.lead());m.put("status",o.status());m.put("quotationId",o.currentQuoteId()==null?null:o.currentQuoteId().toString());m.put("version",o.version());return m; }
    private Map<String,Object> quoteValues(QuoteRow q) { Map<String,Object> m=new LinkedHashMap<>();m.put("quotationId",q.id().toString());m.put("quotationVersion",q.version());m.put("price",q.price().toPlainString());m.put("priceBasis",q.basis());m.put("purchaseUnit",q.purchaseUnit());m.put("conversionFactor",q.factor().toPlainString());m.put("status",q.status());m.put("expiresAt",q.expiresAt()==null?null:q.expiresAt().toString());return m; }

    private PreferredRow preferred(UUID product,boolean lock) { String sql="SELECT product_id,offer_id,active,selection_version,selected_by,selected_at,reason,invalidated_at, invalidation_reason FROM product_preferred_offers WHERE product_id=?"+(lock?" FOR UPDATE":""); return jdbc.sql(sql).param(bytes(product)).query((rs,n)->new PreferredRow(uuid(rs.getBytes(1)),uuid(rs.getBytes(2)),rs.getBoolean(3),rs.getLong(4),uuid(rs.getBytes(5)),rs.getTimestamp(6).toInstant(),rs.getString(7),rs.getTimestamp(8)==null?null:rs.getTimestamp(8).toInstant(),rs.getString(9))).optional().orElse(null); }
    private Map<String,Object> preferredValues(PreferredRow p) { return Map.of("productId",p.productId().toString(),"offerId",p.offerId().toString(),"active",p.active(),"selectionVersion",p.version()); }
    private void invalidatePreference(UUID product,UUID offer,UUID actor,String context,String action,String reason) {
        PreferredRow pref=preferred(product,true); if(pref==null || !pref.active() || !pref.offerId().equals(offer)) return;
        Instant now=clock.instant(); jdbc.sql("UPDATE product_preferred_offers SET active=FALSE,selection_version=selection_version+1,invalidated_at=?,invalidation_reason=? WHERE product_id=? AND active=TRUE")
                .params(Timestamp.from(now),reason,bytes(product)).update();
        String historyAction=action.equals("REMOVED")?"REMOVED":"INVALIDATED";
        jdbc.sql("INSERT INTO product_preferred_offer_history(id,product_id,previous_offer_id,new_offer_id,actor_employee_id,action,reason,occurred_at) VALUES(?,?,?,NULL,?,?,?,?)")
                .params(bytes(UUID.randomUUID()),bytes(product),bytes(offer),bytes(actor),historyAction,reason,Timestamp.from(now)).update();
        audit.recordPreferredOfferChange(actor,context,product,historyAction,preferredValues(pref),Map.of("offerId",offer.toString(),"active",false),reason);
    }

    private void readAuthorization(Jwt principal,OfferRow offer) {
        if(canManage(principal)||authorization.hasCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_READ)) return;
        if(canReadCommercial(principal)) return;
        throw denied();
    }
    private boolean canManage(Jwt p) { return authorization.hasCapability(p,AuthorizationService.GlobalCapability.SUPPLIER_MANAGE); }
    private boolean canReadCommercial(Jwt p) { return authorization.hasCapability(p,AuthorizationService.GlobalCapability.COMMERCIAL_READ); }
    private UUID manager(Jwt p) { return authorization.requireCapability(p,AuthorizationService.GlobalCapability.SUPPLIER_MANAGE); }
    private String context(Jwt p) { return authorization.globalAuthorizationContext(p,AuthorizationService.GlobalCapability.SUPPLIER_MANAGE); }

    private UnitRow unit(String code,boolean ignored) { return jdbc.sql("SELECT quantity_classification FROM units_of_measure WHERE unit_code=?").param(code).query((rs,n)->new UnitRow(QuantityClassification.valueOf(rs.getString(1)))).optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Purchase unit not found.")); }
    private BigDecimal quantity(BigDecimal value,String unit,String label) { BigDecimal normalized=money(value,label); if(normalized.signum()<=0) throw new IllegalArgumentException(label+" must be positive."); QuantityRules.requireValid(normalized,unit(unit,true).classification()); return normalized; }
    private static BigDecimal money(BigDecimal value,String label) { if(value==null) throw new IllegalArgumentException(label+" is required.");BigDecimal n=value.stripTrailingZeros();if(n.scale()>6||n.precision()>19||n.precision()-n.scale()>13)throw new IllegalArgumentException(label+" exceeds DECIMAL(19,6) precision.");return value; }
    private static Integer nonnegative(Integer value,String label) { if(value!=null&&value<0)throw new IllegalArgumentException(label+" cannot be negative.");return value; }
    private static String unitCode(String value) { if(value==null||!value.strip().toUpperCase(java.util.Locale.ROOT).matches("[A-Z]{1,3}"))throw new IllegalArgumentException("Purchase unit code is invalid.");return value.strip().toUpperCase(java.util.Locale.ROOT); }
    private static String optionalText(String value,int max,String label) { if(value==null||value.isBlank())return null;String n=value.strip();if(n.length()>max)throw new IllegalArgumentException(label+" must not exceed "+max+" characters.");return n; }
    private static String requiredReason(String value) { if(value==null||value.isBlank()||value.strip().length()>1000)throw new IllegalArgumentException("A reason of 1 to 1000 characters is required.");return value.strip(); }
    private static String priceBasis(String value) { if(value==null)throw new IllegalArgumentException("Quotation price basis is required.");String n=value.strip().toUpperCase(java.util.Locale.ROOT);if(!List.of("TAX_INCLUSIVE","TAX_EXCLUSIVE").contains(n))throw new IllegalArgumentException("Price basis must be TAX_INCLUSIVE or TAX_EXCLUSIVE.");return n; }
    private static String offerStatus(String value) { String n=value.strip().toUpperCase(java.util.Locale.ROOT);if(!List.of("ACTIVE","INACTIVE").contains(n))throw new IllegalArgumentException("Offer status is invalid.");return n; }
    private static void requireVersion(OfferRow row,Long expected) { if(expected==null||row.version()!=expected)throw conflict("Supplier offer changed; reload and retry."); }
    private static boolean equalNullable(Object a,Object b) { return java.util.Objects.equals(a,b); }
    private static EligibilityBlocker blocker(String code,String message) { return new EligibilityBlocker(code,message); }
    private static OfferRow offerRow(java.sql.ResultSet rs,int n) throws java.sql.SQLException { return new OfferRow(uuid(rs.getBytes("id")),uuid(rs.getBytes("supplier_id")),uuid(rs.getBytes("product_id")),rs.getString("purchase_unit_code"),uuid(rs.getBytes("conversion_id")),(Long)rs.getObject("conversion_version"),rs.getBigDecimal("conversion_factor_snapshot"),rs.getString("supplier_product_code"),rs.getString("supplier_product_description"),rs.getBigDecimal("minimum_order_quantity"),rs.getBigDecimal("order_increment"),(Integer)rs.getObject("lead_time_days"),rs.getString("lifecycle_status"),uuid(rs.getBytes("current_quotation_id")),rs.getTimestamp("created_at").toInstant(),rs.getTimestamp("updated_at").toInstant(),rs.getLong("version")); }
    private static ProductRow productRow(java.sql.ResultSet rs,int n) throws java.sql.SQLException { return new ProductRow(uuid(rs.getBytes("id")),rs.getString("sku"),rs.getString("product_name"),uuid(rs.getBytes("category_id")),rs.getString("base_unit_code"),rs.getString("lifecycle_status"),rs.getString("tax_treatment"),rs.getLong("version")); }
    private static SupplierRow supplierRow(java.sql.ResultSet rs,int n) throws java.sql.SQLException { return new SupplierRow(uuid(rs.getBytes("id")),rs.getString("supplier_code"),rs.getString("legal_name"),rs.getString("payment_term_type"),(Integer)rs.getObject("credit_days"),(Integer)rs.getObject("lead_time_days"),rs.getString("lifecycle_status"),rs.getLong("version")); }
    private static QuoteRow quoteRow(java.sql.ResultSet rs,int n) throws java.sql.SQLException { return new QuoteRow(uuid(rs.getBytes("id")),uuid(rs.getBytes("offer_id")),rs.getLong("quotation_version"),rs.getString("supplier_reference"),rs.getBigDecimal("price_per_purchase_unit"),rs.getString("price_basis"),rs.getString("purchase_unit_snapshot"),uuid(rs.getBytes("conversion_id_snapshot")),(Long)rs.getObject("conversion_version_snapshot"),rs.getBigDecimal("conversion_factor_snapshot"),rs.getTimestamp("effective_from").toInstant(),rs.getTimestamp("expires_at")==null?null:rs.getTimestamp("expires_at").toInstant(),rs.getTimestamp("effective_to")==null?null:rs.getTimestamp("effective_to").toInstant(),rs.getString("quotation_status"),rs.getString("commercial_notes"),rs.getString("change_reason"),uuid(rs.getBytes("created_by")),rs.getTimestamp("created_at").toInstant()); }
    private static ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND,"Supplier offer not found."); }
    private static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT,message); }
    private static AccessDeniedException denied() { return new AccessDeniedException("The requested supplier commercial action is not authorized."); }
    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    private static byte[] bytesOrNull(UUID id) { return id==null?null:bytes(id); }
    private static UUID uuid(byte[] value) { if(value==null)return null;ByteBuffer b=ByteBuffer.wrap(value);return new UUID(b.getLong(),b.getLong()); }

    record CreateOfferInput(UUID supplierId,UUID productId,String purchaseUnitCode,String supplierProductCode,String supplierProductDescription,BigDecimal minimumOrderQuantity,BigDecimal orderIncrement,Integer leadTimeDays) { }
    record UpdateOfferInput(String purchaseUnitCode,String supplierProductCode,String supplierProductDescription,BigDecimal minimumOrderQuantity,BigDecimal orderIncrement,Integer leadTimeDays,Long expectedVersion,String reason) { }
    record VersionedReason(Long expectedVersion,String reason) { }
    record QuotationInput(String supplierReference,BigDecimal pricePerPurchaseUnit,String priceBasis,Instant expiresAt,String commercialNotes,Long expectedOfferVersion,String reason) { }
    record PreferredInput(UUID offerId,Long expectedSelectionVersion,String reason) { }
    record OfferResponse(UUID id,UUID supplierId,String supplierCode,String supplierName,UUID productId,String productSku,String productName,String purchaseUnit,UUID conversionId,Long conversionVersion,String conversionFactor,String supplierProductCode,String supplierProductDescription,String minimumOrderQuantity,String orderIncrement,Integer leadTimeDays,Integer effectiveLeadTimeDays,String lifecycleStatus,UUID currentQuotationId,Instant createdAt,Instant updatedAt,long version) { }
    record OfferPage(List<OfferResponse> content,int page,int size,long totalElements) { }
    record QuotationResponse(UUID id,UUID offerId,long quotationVersion,String supplierReference,String pricePerPurchaseUnit,String currency,String priceBasis,String purchaseUnit,UUID conversionId,Long conversionVersion,String conversionFactor,Instant effectiveFrom,Instant expiresAt,Instant effectiveTo,String status,boolean expired,String commercialNotes,String reason,UUID createdBy,Instant createdAt) { }
    record EligibilityBlocker(String code,String message) { }
    record OfferEligibility(UUID offerId,boolean eligible,List<EligibilityBlocker> blockers,String purchaseUnit,String conversionFactor,String minimumOrderQuantity,String orderIncrement,Integer effectiveLeadTimeDays) { }
    record PurchaseRecommendation(String requiredBaseQuantity,String recommendedPurchaseQuantity,String purchaseUnit,String conversionFactor,String resultingBaseQuantity,String additionalBaseQuantity) { }
    record PreferredOfferResponse(UUID productId,UUID selectedOfferId,boolean persistedSelection,boolean selectionActive,boolean effective,String blocker,Instant selectedAt,long selectionVersion,OfferResponse offer) { }

    private record ProductRow(UUID id,String sku,String name,UUID categoryId,String baseUnit,String status,String taxTreatment,long version) { }
    private record SupplierRow(UUID id,String code,String name,String paymentType,Integer creditDays,Integer lead,String status,long version) { }
    private record OfferRow(UUID id,UUID supplierId,UUID productId,String purchaseUnit,UUID conversionId,Long conversionVersion,BigDecimal factor,String code,String description,BigDecimal minimum,BigDecimal increment,Integer lead,String status,UUID currentQuoteId,Instant createdAt,Instant updatedAt,long version) { }
    private record Conversion(UUID id,Long version,BigDecimal factor,boolean enabled) { Conversion(UUID id,Long version,BigDecimal factor) { this(id,version,factor,true); } }
    private record UnitRow(QuantityClassification classification) { }
    private record QuoteRow(UUID id,UUID offerId,long version,String reference,BigDecimal price,String basis,String purchaseUnit,UUID conversionId,Long conversionVersion,BigDecimal factor,Instant effectiveFrom,Instant expiresAt,Instant effectiveTo,String status,String notes,String reason,UUID actor,Instant createdAt) { }
    private record PreferredRow(UUID productId,UUID offerId,boolean active,long version,UUID actor,Instant selectedAt,String reason,Instant invalidatedAt,String invalidationReason) { }
}
