package com.stockflow.catalogue;

import com.stockflow.supplier.SupplierOfferDependencyService;
import com.stockflow.employee.AuthorizationService;
import com.stockflow.platform.audit.BusinessAuditService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.dao.DataIntegrityViolationException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Commercial reads and writes are field-filtered through explicit organization-wide capabilities. */
@Service
@Transactional(readOnly = true)
public class ProductCommercialService {
    private final JdbcClient jdbc;
    private final ProductRepository products;
    private final AuthorizationService authorization;
    private final BusinessAuditService audit;
    private final Clock clock;
    private final SupplierOfferDependencyService offerDependencies;
    @PersistenceContext private EntityManager entityManager;

    ProductCommercialService(JdbcClient jdbc, ProductRepository products, AuthorizationService authorization, BusinessAuditService audit, Clock clock,
                            SupplierOfferDependencyService offerDependencies) {
        this.jdbc = jdbc; this.products = products; this.authorization = authorization; this.audit = audit; this.clock = clock; this.offerDependencies = offerDependencies;
    }

    @Transactional
    CommercialResponse get(Jwt principal, UUID productId) {
        UUID actor = requireAnyCommercialRead(principal);
        boolean cost = hasCapability(principal, "PURCHASE_COST_READ", "PURCHASE_COST_MANAGE");
        boolean selling = hasCapability(principal, "SELLING_PRICE_READ", "SELLING_PRICE_MANAGE");
        boolean catalogue = hasCapability(principal, "COMMERCIAL_READ");
        CommercialResponse response = jdbc.sql("SELECT * FROM products WHERE id=:id").param("id", bytes(productId)).query((rs, row) ->
                new CommercialResponse(productId, (cost || catalogue || isSuperAdmin(principal)) ? rs.getString("purchase_reference_cost") : null,
                        (selling || catalogue || isSuperAdmin(principal)) ? rs.getString("standard_selling_price") : null,
                        rs.getString("price_currency"), rs.getString("price_basis"), rs.getString("tax_treatment"),
                        rs.getString("gst_rate"), rs.getString("hsn_code"), rs.getString("primary_barcode"),
                        rs.getString("primary_barcode_type"), rs.getLong("version"))).optional().orElseThrow(ProductCommercialService::notFound);
        return response;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    CommercialResponse setPrice(Jwt principal, UUID id, PriceCommand command, String type) {
        AuthorizationService.GlobalCapability capability=type.equals("PURCHASE_REFERENCE_COST")
                ? AuthorizationService.GlobalCapability.PURCHASE_COST_MANAGE : AuthorizationService.GlobalCapability.SELLING_PRICE_MANAGE;
        UUID actor = authorization.requireCapability(principal,capability);
        if (command == null) throw new IllegalArgumentException("Price fields are required.");
        String reason = CommercialRules.reason(command.reason());
        BigDecimal value = command.value() == null ? null : CommercialRules.money(command.value());
        if (type.equals("STANDARD_SELLING_PRICE") && (value == null || value.signum() <= 0))
            throw new IllegalArgumentException("A positive selling price is required.");
        ProductRow product = lock(id, command.expectedVersion());
        String column = type.equals("PURCHASE_REFERENCE_COST") ? "purchase_reference_cost" : "standard_selling_price";
        BigDecimal previous = type.equals("PURCHASE_REFERENCE_COST") ? product.cost : product.selling;
        if (java.util.Objects.equals(previous, value)) return getLocked(product, principal);
        long next = bump(product);
        jdbc.sql("UPDATE products SET " + column + "=:value WHERE id=:id")
                .param("value", value).param("id", bytes(id)).update();
        Map<String,Object> priceParams = new LinkedHashMap<>();
        priceParams.put("id", bytes(UUID.randomUUID())); priceParams.put("product", bytes(id)); priceParams.put("type", type);
        priceParams.put("previous", previous); priceParams.put("value", value); priceParams.put("actor", bytes(actor));
        priceParams.put("reason", reason); priceParams.put("at", Timestamp.from(clock.instant())); priceParams.put("version", next);
        jdbc.sql("""
                INSERT INTO product_price_history(id,product_id,price_type,previous_value,new_value,currency,actor_employee_id,
                reason,effective_at,configuration_version,correlation_id)
                VALUES(:id,:product,:type,:previous,:value,'INR',:actor,:reason,:at,:version,NULL)
                """).params(priceParams).update();
        audit.recordProductChange(actor,context(principal,capability),id,"PRICE_"+type,priceValues(previous),priceValues(value),reason);
        return getLocked(new ProductRow(id, next, product.status, product.baseUnit), principal);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    CommercialResponse setBarcode(Jwt principal, UUID id, BarcodeCommand command) {
        UUID actor = authorization.requireCapability(principal, AuthorizationService.GlobalCapability.BARCODE_CONVERSION_MANAGE);
        if (command == null) throw new IllegalArgumentException("Barcode fields are required.");
        String reason = CommercialRules.reason(command.reason());
        ProductRow p = lock(id, command.expectedVersion());
        String type = command.value() == null ? null : CommercialRules.barcodeType(command.type());
        if (command.value() != null) CommercialRules.canonicalBarcode(type, command.value());
        String old = scalar("SELECT primary_barcode FROM products WHERE id=:id", id);
        String oldType = scalar("SELECT primary_barcode_type FROM products WHERE id=:id", id);
        if (java.util.Objects.equals(old, command.value()) && java.util.Objects.equals(oldType, type)) return getLocked(p, principal);
        long version = bump(p);
        try {
            jdbc.sql("UPDATE products SET primary_barcode=:value,primary_barcode_type=:type WHERE id=:id")
                    .param("value", command.value()).param("type", type).param("id", bytes(id)).update();
        } catch (DataIntegrityViolationException duplicate) { throw conflict("Primary barcode is already assigned to a product."); }
        Map<String,Object> before = new LinkedHashMap<>(); before.put("primaryBarcode", old); before.put("type", oldType);
        Map<String,Object> after = new LinkedHashMap<>(); after.put("primaryBarcode", command.value()); after.put("type", type);
        history(id, "BARCODE", null, before, after, actor, reason, version);
        audit.recordProductChange(actor,context(principal,AuthorizationService.GlobalCapability.BARCODE_CONVERSION_MANAGE),id,"BARCODE_CHANGED",before,after,reason);
        return getLocked(new ProductRow(id, version, p.status, p.baseUnit), principal);
    }

    @Transactional
    ProductCommercialService.BarcodeLookup lookupBarcode(Jwt principal, String type, String barcode) {
        requireAnyCommercialRead(principal);
        if (barcode == null || barcode.isBlank() || !barcode.equals(barcode.strip())) throw new IllegalArgumentException("Exact barcode is required.");
        type = CommercialRules.barcodeType(type);
        String canonical = CommercialRules.canonicalBarcode(type, barcode);
        String sql = type.equals("GTIN")
                ? "SELECT id,sku,product_name,lifecycle_status FROM products WHERE canonical_gtin=:barcode"
                : "SELECT id,sku,product_name,lifecycle_status FROM products WHERE primary_barcode_type='INTERNAL' AND primary_barcode=:barcode";
        return jdbc.sql(sql)
                .param("barcode", canonical).query((rs, row) -> new BarcodeLookup(CategoryCatalogueStore.uuid(rs.getBytes("id")),
                        rs.getString("sku"), rs.getString("product_name"), rs.getString("lifecycle_status")))
                .optional().orElseThrow(ProductCommercialService::notFound);
    }

    @Transactional
    List<PriceHistory> priceHistory(Jwt principal, UUID id) {
        requireAnyCommercialRead(principal);
        requireExists(id);
        boolean cost = hasCapability(principal,"PURCHASE_COST_READ","PURCHASE_COST_MANAGE","COMMERCIAL_READ") || isSuperAdmin(principal);
        boolean selling = hasCapability(principal,"SELLING_PRICE_READ","SELLING_PRICE_MANAGE","COMMERCIAL_READ") || isSuperAdmin(principal);
        String visibility = cost && selling ? "" : cost ? " AND price_type='PURCHASE_REFERENCE_COST'" : selling ? " AND price_type='STANDARD_SELLING_PRICE'" : " AND 1=0";
        return jdbc.sql("SELECT price_type,previous_value,new_value,currency,actor_employee_id,reason,effective_at,configuration_version,correlation_id FROM product_price_history WHERE product_id=:id"+visibility+" ORDER BY effective_at,id")
                .param("id", bytes(id)).query((rs, row) -> new PriceHistory(rs.getString("price_type"),rs.getString("previous_value"),rs.getString("new_value"),rs.getString("currency"),CategoryCatalogueStore.uuid(rs.getBytes("actor_employee_id")),rs.getString("reason"),rs.getTimestamp("effective_at").toInstant().toString(),rs.getLong("configuration_version"),rs.getString("correlation_id"))).list();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    CommercialResponse setTax(Jwt principal, UUID id, TaxCommand command) {
        UUID actor = authorization.requireSuperAdminGlobal(principal);
        if (command == null) throw new IllegalArgumentException("Tax fields are required.");
        String reason = CommercialRules.reason(command.reason());
        BigDecimal rate = command.rate() == null ? null : CommercialRules.rate(command.rate());
        String treatment = command.treatment() == null ? null : command.treatment().strip().toUpperCase(java.util.Locale.ROOT);
        String hsn = command.hsn() == null || command.hsn().isBlank() ? null : command.hsn().strip();
        CommercialRules.requireTax(treatment, rate, hsn);
        ProductRow p = lock(id, command.expectedVersion());
        Map<String,Object> before = taxValues(id);
        if (java.util.Objects.equals(before.get("treatment"), treatment) && java.util.Objects.equals(before.get("rate"), rate == null ? null : rate.toPlainString()) && java.util.Objects.equals(before.get("hsn"), hsn)) return getLocked(p, principal);
        long version = bump(p);
        jdbc.sql("UPDATE products SET tax_treatment=:t,gst_rate=:r,hsn_code=:h WHERE id=:id")
                .param("t", treatment).param("r", rate).param("h", hsn).param("id", bytes(id)).update();
        Map<String,Object> after = taxValues(id);
        history(id,"TAX",null,before,after,actor,reason,version);
        audit.recordProductChange(actor,"SUPER_ADMIN:GLOBAL",id,"TAX_CONFIGURATION_CHANGED",before,after,reason);
        if ("UNCONFIGURED".equals(treatment) && !"UNCONFIGURED".equals(before.get("treatment")))
            offerDependencies.productTaxBecameUnconfigured(id,actor,"SUPER_ADMIN:GLOBAL","Product tax configuration became unconfigured: "+reason);
        return getLocked(new ProductRow(id,version,p.status,p.baseUnit), principal);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    ConversionResponse createConversion(Jwt principal, UUID id, ConversionCommand command) {
        UUID actor = authorization.requireCapability(principal, AuthorizationService.GlobalCapability.BARCODE_CONVERSION_MANAGE);
        if (command == null) throw new IllegalArgumentException("Conversion fields are required.");
        String reason = CommercialRules.reason(command.reason());
        BigDecimal factor = CommercialRules.factor(command.factor());
        String alternative = ProductCatalogueService.canonicalUnit(command.alternativeUnit());
        ProductRow p = lock(id, command.expectedProductVersion());
        ensureWritable(p);
        if (p.baseUnit == null) throw new IllegalArgumentException("Product base unit must be configured before conversions.");
        if (p.baseUnit.equals(alternative)) throw new IllegalArgumentException("Alternative unit cannot equal the product base unit.");
        UnitOfMeasureRow base = units(p.baseUnit), alt = units(alternative);
        UUID conversionId = UUID.randomUUID();
        long productVersion = bump(p);
        Timestamp now = Timestamp.from(clock.instant());
        try {
            jdbc.sql("INSERT INTO product_unit_conversions(id,product_id,alternative_unit_code,conversion_factor,enabled,version,created_at,updated_at) VALUES(:id,:p,:u,:f,TRUE,0,:now,:now)")
                    .params(Map.of("id",bytes(conversionId),"p",bytes(id),"u",alternative,"f",factor,"now",now)).update();
        } catch (DataIntegrityViolationException duplicate) { throw conflict("A conversion for this alternative unit already exists."); }
        Map<String,Object> after = conversionValues(alternative,factor,true,base,alt);
        history(id,"CONVERSION",conversionId,null,after,actor,reason,productVersion);
        audit.recordProductChange(actor,context(principal,AuthorizationService.GlobalCapability.BARCODE_CONVERSION_MANAGE),id,"CONVERSION_CREATED",null,after,reason);
        return new ConversionResponse(conversionId,alternative,p.baseUnit,factor.toPlainString(),true,0L,productVersion);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ConversionResponse updateConversion(Jwt principal, UUID id, UUID conversionId, ConversionCommand command, boolean enabledOnly) {
        UUID actor = authorization.requireCapability(principal, AuthorizationService.GlobalCapability.BARCODE_CONVERSION_MANAGE);
        if (command == null) throw new IllegalArgumentException("Conversion fields are required.");
        String reason = CommercialRules.reason(command.reason());
        ProductRow p = lock(id, command.expectedProductVersion()); ensureWritable(p);
        ConversionRow old = conversion(id, conversionId);
        if (command.expectedConversionVersion() == null) throw new IllegalArgumentException("Expected conversion version is required.");
        if (old.version != command.expectedConversionVersion()) throw conflict("Conversion changed; reload and retry.");
        if (enabledOnly && command.enabled() == null) throw new IllegalArgumentException("Enabled state is required.");
        BigDecimal factor = enabledOnly ? old.factor : CommercialRules.factor(command.factor());
        boolean enabled = enabledOnly ? command.enabled() : old.enabled;
        if (!enabledOnly && command.alternativeUnit() != null && !old.unit.equals(ProductCatalogueService.canonicalUnit(command.alternativeUnit())))
            throw new IllegalArgumentException("Alternative unit identity is immutable; disable this conversion and create another.");
        if (p.baseUnit == null) throw new IllegalStateException("Conversion exists without a product base unit.");
        UnitOfMeasureRow base = units(p.baseUnit), alt = units(old.unit);
        Map<String,Object> before = conversionValues(old.unit,old.factor,old.enabled,base,alt);
        Map<String,Object> after = conversionValues(old.unit,factor,enabled,base,alt);
        if (before.equals(after)) return new ConversionResponse(conversionId,old.unit,p.baseUnit,old.factor.toPlainString(),old.enabled,old.version,p.version);
        long pv=bump(p), cv=old.version+1;
        jdbc.sql("UPDATE product_unit_conversions SET conversion_factor=:f,enabled=:e,version=:v,updated_at=:now WHERE id=:id")
                .params(Map.of("f",factor,"e",enabled,"v",cv,"now",Timestamp.from(clock.instant()),"id",bytes(conversionId))).update();
        history(id,"CONVERSION",conversionId,before,after,actor,reason,pv);
        offerDependencies.conversionChanged(id,conversionId,actor,context(principal,AuthorizationService.GlobalCapability.BARCODE_CONVERSION_MANAGE),"Product conversion changed; offer activation requires explicit revalidation.");
        audit.recordProductChange(actor,context(principal,AuthorizationService.GlobalCapability.BARCODE_CONVERSION_MANAGE),id,"CONVERSION_CHANGED",before,after,reason);
        return new ConversionResponse(conversionId,old.unit,p.baseUnit,factor.toPlainString(),enabled,cv,pv);
    }

    @Transactional
    List<ConversionResponse> conversions(Jwt principal, UUID id) {
        requireCatalogueRead(principal);
        ProductRow p = read(id);
        return jdbc.sql("SELECT id,alternative_unit_code,conversion_factor,enabled,version FROM product_unit_conversions WHERE product_id=:p ORDER BY alternative_unit_code")
                .param("p",bytes(id)).query((rs,row)->new ConversionResponse(CategoryCatalogueStore.uuid(rs.getBytes("id")),rs.getString("alternative_unit_code"),p.baseUnit,rs.getBigDecimal("conversion_factor").toPlainString(),rs.getBoolean("enabled"),rs.getLong("version"),p.version)).list();
    }

    @Transactional
    List<Map<String,Object>> configurationHistory(Jwt principal, UUID id) {
        requireCatalogueRead(principal); requireExists(id);
        return jdbc.sql("SELECT configuration_type,configuration_id,previous_values,new_values,actor_employee_id,reason,effective_at,configuration_version FROM product_configuration_history WHERE product_id=:id ORDER BY effective_at,id")
                .param("id",bytes(id)).query((rs,row)->Map.<String,Object>of("type",rs.getString("configuration_type"),"configurationId",rs.getBytes("configuration_id")==null?"":CategoryCatalogueStore.uuid(rs.getBytes("configuration_id")).toString(),"previous",rs.getString("previous_values")==null?"":rs.getString("previous_values"),"current",rs.getString("new_values"),"actorId",CategoryCatalogueStore.uuid(rs.getBytes("actor_employee_id")),"reason",rs.getString("reason"),"effectiveAt",rs.getTimestamp("effective_at").toInstant().toString(),"configurationVersion",rs.getLong("configuration_version"))).list();
    }

    private ProductRow lock(UUID id, Long expected) {
        ProductRow row = jdbc.sql("SELECT lifecycle_status,base_unit_code,version,purchase_reference_cost,standard_selling_price FROM products WHERE id=:id FOR UPDATE").param("id",bytes(id))
                .query((rs,n)->new ProductRow(id,rs.getLong("version"),rs.getString("lifecycle_status"),rs.getString("base_unit_code"),rs.getBigDecimal("purchase_reference_cost"),rs.getBigDecimal("standard_selling_price"))).optional().orElseThrow(ProductCommercialService::notFound);
        ensureWritable(row);
        if (expected == null || expected != row.version) throw conflict("Product was changed by another request; reload and retry.");
        return row;
    }
    private ProductRow read(UUID id) { return jdbc.sql("SELECT lifecycle_status,base_unit_code,version,purchase_reference_cost,standard_selling_price FROM products WHERE id=:id").param("id",bytes(id)).query((rs,n)->new ProductRow(id,rs.getLong("version"),rs.getString("lifecycle_status"),rs.getString("base_unit_code"),rs.getBigDecimal("purchase_reference_cost"),rs.getBigDecimal("standard_selling_price"))).optional().orElseThrow(ProductCommercialService::notFound); }
    private long bump(ProductRow p) {
        int updated = jdbc.sql("UPDATE products SET version=version+1 WHERE id=:id AND version=:v")
                .params(Map.of("id",bytes(p.id),"v",p.version)).update();
        if (updated != 1) throw conflict("Product was changed by another request; reload it and retry.");
        products.findLockedById(p.id).ifPresent(entityManager::refresh);
        return p.version+1;
    }
    private CommercialResponse getLocked(ProductRow p, Jwt principal) {
        CommercialResponse response = jdbc.sql("SELECT * FROM products WHERE id=:id").param("id",bytes(p.id)).query((rs,row)->new CommercialResponse(p.id,
                rs.getString("purchase_reference_cost"),rs.getString("standard_selling_price"),rs.getString("price_currency"),rs.getString("price_basis"),
                rs.getString("tax_treatment"),rs.getString("gst_rate"),rs.getString("hsn_code"),rs.getString("primary_barcode"),rs.getString("primary_barcode_type"),rs.getLong("version"))).single();
        return mask(response,principal);
    }

    private CommercialResponse mask(CommercialResponse value, Jwt principal) {
        boolean admin=isSuperAdmin(principal), catalogue=hasCapability(principal,"COMMERCIAL_READ");
        boolean cost=admin||catalogue||hasCapability(principal,"PURCHASE_COST_READ","PURCHASE_COST_MANAGE");
        boolean selling=admin||catalogue||hasCapability(principal,"SELLING_PRICE_READ","SELLING_PRICE_MANAGE");
        return new CommercialResponse(value.productId(),cost?value.purchaseReferenceCost():null,selling?value.standardSellingPrice():null,
                value.currency(),value.priceBasis(),value.taxTreatment(),value.gstRate(),value.hsn(),value.primaryBarcode(),value.barcodeType(),value.version());
    }

    private UUID requireAnyCommercialRead(Jwt principal) {
        UUID actor=tryCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_READ);
        if(actor==null) actor=tryCapability(principal,AuthorizationService.GlobalCapability.SELLING_PRICE_READ);
        if(actor==null) actor=tryCapability(principal,AuthorizationService.GlobalCapability.COMMERCIAL_READ);
        if(actor==null) actor=tryCapability(principal,AuthorizationService.GlobalCapability.BARCODE_CONVERSION_MANAGE);
        if(actor==null) actor=tryCapability(principal,AuthorizationService.GlobalCapability.CATALOGUE_READ);
        if(actor==null) actor=tryCapability(principal,AuthorizationService.GlobalCapability.PRODUCT_MANAGE);
        if(actor==null) actor=trySuperAdmin(principal);
        if(actor==null) throw new org.springframework.security.access.AccessDeniedException("Commercial information is not authorized.");
        return actor;
    }

    private void requireCatalogueRead(Jwt principal) {
        if(tryCapability(principal,AuthorizationService.GlobalCapability.CATALOGUE_READ)==null
                && tryCapability(principal,AuthorizationService.GlobalCapability.BARCODE_CONVERSION_MANAGE)==null
                && tryCapability(principal,AuthorizationService.GlobalCapability.PRODUCT_MANAGE)==null
                && trySuperAdmin(principal)==null) throw new org.springframework.security.access.AccessDeniedException("Catalogue configuration is not authorized.");
    }

    private boolean hasCapability(Jwt principal, String... caps) {
        for(String cap:caps) if(tryCapability(principal,AuthorizationService.GlobalCapability.valueOf(cap))!=null) return true;
        return false;
    }
    private UUID tryCapability(Jwt principal, AuthorizationService.GlobalCapability capability) {
        return authorization.hasCapability(principal,capability) ? UUID.fromString(principal.getSubject()) : null;
    }
    private boolean isSuperAdmin(Jwt principal) { return trySuperAdmin(principal)!=null; }
    private String context(Jwt principal,AuthorizationService.GlobalCapability capability) { return authorization.globalAuthorizationContext(principal,capability); }
    private UUID trySuperAdmin(Jwt principal) {
        return authorization.hasSuperAdminGlobal(principal) ? UUID.fromString(principal.getSubject()) : null;
    }
    private UnitOfMeasureRow units(String code) { return jdbc.sql("SELECT quantity_classification FROM units_of_measure WHERE unit_code=:u").param("u",code).query((rs,n)->new UnitOfMeasureRow(code,QuantityClassification.valueOf(rs.getString(1)))).optional().orElseThrow(()->new IllegalArgumentException("Unit is not in the approved unit catalogue.")); }
    private ConversionRow conversion(UUID product, UUID conversion) { return jdbc.sql("SELECT alternative_unit_code,conversion_factor,enabled,version FROM product_unit_conversions WHERE product_id=:p AND id=:id FOR UPDATE").params(Map.of("p",bytes(product),"id",bytes(conversion))).query((rs,n)->new ConversionRow(rs.getString(1),rs.getBigDecimal(2),rs.getBoolean(3),rs.getLong(4))).optional().orElseThrow(ProductCommercialService::notFound); }
    private String scalar(String sql, UUID id) { return jdbc.sql(sql).param("id",bytes(id)).query(String.class).optional().orElse(null); }
    private void requireExists(UUID id) { read(id); }
    private Map<String,Object> taxValues(UUID id) { return jdbc.sql("SELECT tax_treatment,gst_rate,hsn_code FROM products WHERE id=:id").param("id",bytes(id)).query((rs,n)->{Map<String,Object> m=new LinkedHashMap<>();m.put("treatment",rs.getString(1));m.put("rate",rs.getString(2));m.put("hsn",rs.getString(3));return m;}).single(); }
    private void history(UUID product,String type,UUID config,Map<String,Object> before,Map<String,Object> after,UUID actor,String reason,long version) {
        try { Map<String,Object> args=new LinkedHashMap<>(); args.put("id",bytes(UUID.randomUUID()));args.put("p",bytes(product));args.put("t",type);args.put("c",config==null?null:bytes(config));args.put("before",before==null?null:json(before));args.put("after",json(after));args.put("actor",bytes(actor));args.put("reason",reason);args.put("at",Timestamp.from(clock.instant()));args.put("v",version);
            jdbc.sql("INSERT INTO product_configuration_history(id,product_id,configuration_type,configuration_id,previous_values,new_values,actor_employee_id,reason,effective_at,configuration_version,correlation_id) VALUES(:id,:p,:t,:c,CAST(:before AS JSON),CAST(:after AS JSON),:actor,:reason,:at,:v,NULL)").params(args).update();
        } catch (Exception ex) { throw ex; }
    }
    private String json(Map<String,Object> m) { if(m==null)return "null"; return m.entrySet().stream().map(e->"\""+e.getKey()+"\":"+(e.getValue()==null?"null":"\""+e.getValue().toString().replace("\\","\\\\").replace("\"","\\\"")+"\"")).reduce((a,b)->a+","+b).map(s->"{"+s+"}").orElse("{}"); }
    private static Map<String,Object> priceValues(BigDecimal value) { Map<String,Object> m=new LinkedHashMap<>();m.put("currency","INR");m.put("value",value==null?null:value.toPlainString());return m; }
    private static Map<String,Object> conversionValues(String unit,BigDecimal factor,boolean enabled,UnitOfMeasureRow base,UnitOfMeasureRow alt) { return Map.of("alternativeUnit",unit,"baseUnit",base.code(),"factor",factor.toPlainString(),"enabled",enabled,"alternativeClassification",alt.classification().name(),"baseClassification",base.classification().name()); }
    private static void ensureWritable(ProductRow p) { if ("ARCHIVED".equals(p.status)) throw conflict("Archived products are read-only; restore before changing them."); }
    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    private static ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND,"Product or configuration was not found."); }
    private static ResponseStatusException conflict(String s) { return new ResponseStatusException(HttpStatus.CONFLICT,s); }
    private record ProductRow(UUID id,long version,String status,String baseUnit,BigDecimal cost,BigDecimal selling) {
        ProductRow(UUID id,long version,String status,String baseUnit) { this(id,version,status,baseUnit,null,null); }
    }
    private record ConversionRow(String unit,BigDecimal factor,boolean enabled,long version) { }
    private record UnitOfMeasureRow(String code,QuantityClassification classification) { }
    record PriceCommand(String value,Long expectedVersion,String reason) { }
    record BarcodeCommand(String type,String value,Long expectedVersion,String reason) { }
    record TaxCommand(String treatment,String rate,String hsn,Long expectedVersion,String reason) { }
    public record ConversionCommand(String alternativeUnit,String factor,Boolean enabled,Long expectedProductVersion,Long expectedConversionVersion,String reason) { }
    record CommercialResponse(UUID productId,String purchaseReferenceCost,String standardSellingPrice,String currency,String priceBasis,String taxTreatment,String gstRate,String hsn,String primaryBarcode,String barcodeType,Long version) { }
    record BarcodeLookup(UUID id,String sku,String name,String status) { }
    public record ConversionResponse(UUID id,String alternativeUnit,String baseUnit,String factor,boolean enabled,Long version,Long productVersion) { }
    record PriceHistory(String priceType,String previousValue,String newValue,String currency,UUID actorId,String reason,String effectiveAt,Long configurationVersion,String correlationId) { }
}
