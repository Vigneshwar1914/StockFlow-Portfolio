package com.stockflow.platform.audit;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.nio.ByteBuffer;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/** Append-only business change history, separate from security event auditing. */
@Service
public class BusinessAuditService {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final JsonMapper json;

    public BusinessAuditService(JdbcTemplate jdbc, Clock clock, JsonMapper json) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.json = json;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordCategoryChange(UUID actor, UUID categoryId, String action, Map<String, ?> before,
                                     Map<String, ?> after, String reason) {
        recordChange(actor, "SUPER_ADMIN:GLOBAL", "CATEGORY", categoryId, action, before, after, reason);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordCategoryChange(UUID actor,String authorizationContext,UUID categoryId,String action,
                                     Map<String,?> before,Map<String,?> after,String reason) {
        recordChange(actor,authorizationContext,"CATEGORY",categoryId,action,before,after,reason);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordProductChange(UUID actor, UUID productId, String action, Map<String, ?> before,
                                    Map<String, ?> after, String reason) {
        recordChange(actor, "SUPER_ADMIN:GLOBAL", "PRODUCT", productId, action, before, after, reason);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordProductChange(UUID actor,String authorizationContext,UUID productId,String action,
                                    Map<String,?> before,Map<String,?> after,String reason) {
        recordChange(actor,authorizationContext,"PRODUCT",productId,action,before,after,reason);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordGlobalGrantChange(UUID actor,UUID employeeId,UUID grantId,String role,String action,String reason) {
        recordChange(actor,"SUPER_ADMIN:GLOBAL","GLOBAL_GRANT",grantId,action,null,
                Map.of("employeeId",employeeId.toString(),"role",role),reason);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordSupplierChange(UUID actor, String authorizationContext, UUID supplierId, String action,
                                     Map<String, ?> before, Map<String, ?> after, String reason) {
        recordChange(actor, authorizationContext, "SUPPLIER", supplierId, action, before, after, reason);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordWarehouseChange(UUID actor, String authorizationContext, UUID warehouseId, String action,
                                      Map<String, ?> before, Map<String, ?> after, String reason) {
        recordChange(actor, authorizationContext, "WAREHOUSE", warehouseId, action, before, after, reason);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordProductWarehouseMappingChange(UUID actor, String authorizationContext, UUID mappingId,
                                                     String action, Map<String, ?> before,
                                                     Map<String, ?> after, String reason) {
        recordChange(actor, authorizationContext, "PRODUCT_WAREHOUSE_MAPPING", mappingId, action, before, after, reason);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordInventoryMovement(UUID actor, String authorizationContext, UUID movementId,
                                        Map<String, ?> before, Map<String, ?> after, String reason, UUID correlationId) {
        recordChange(actor, authorizationContext, "STOCK_MOVEMENT", movementId, "STOCK_MOVEMENT_POSTED",
                before, after, reason, correlationId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordOpeningStockChange(UUID actor, String authorizationContext, UUID entryId, String action,
                                         Map<String, ?> before, Map<String, ?> after, String reason, UUID correlationId) {
        recordChange(actor, authorizationContext, "OPENING_STOCK", entryId, action, before, after, reason, correlationId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordPurchaseOrderChange(UUID actor,String authorizationContext,UUID orderId,String action,
                                          Map<String,?> before,Map<String,?> after,String reason,UUID correlationId) {
        recordChange(actor,authorizationContext,"PURCHASE_ORDER",orderId,action,before,after,reason,correlationId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordGoodsReceiptChange(UUID actor,String authorizationContext,UUID receiptId,String action,
                                         Map<String,?> before,Map<String,?> after,String reason,UUID correlationId) {
        recordChange(actor,authorizationContext,"GOODS_RECEIPT",receiptId,action,before,after,reason,correlationId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordCustomerChange(UUID actor,String authorizationContext,UUID customerId,String action,
                                     Map<String,?> before,Map<String,?> after,String reason) {
        recordChange(actor,authorizationContext,"CUSTOMER",customerId,action,before,after,reason);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordWarehouseTransferChange(UUID actor,String authorizationContext,UUID transferId,String action,
                                              Map<String,?> before,Map<String,?> after,String reason,UUID correlationId) {
        recordChange(actor,authorizationContext,"WAREHOUSE_TRANSFER",transferId,action,before,after,reason,correlationId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordStockAdjustmentChange(UUID actor,String authorizationContext,UUID adjustmentId,String action,
                                           Map<String,?> before,Map<String,?> after,String reason,UUID correlationId) {
        recordChange(actor,authorizationContext,"STOCK_ADJUSTMENT",adjustmentId,action,before,after,reason,correlationId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordWarehouseTransferEvent(UUID actor,String authorizationContext,UUID transferId,String action,
                                             Map<String,?> before,Map<String,?> after,String reason,UUID correlationId) {
        recordChange(actor,authorizationContext,"WAREHOUSE_TRANSFER_EVENT",transferId,action,before,after,reason,correlationId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordSettingsChange(UUID actor,String authorizationContext,String resourceType,UUID resourceId,
                                     Map<String,?> before,Map<String,?> after,String reason) {
        recordChange(actor,authorizationContext,resourceType,resourceId,"SETTINGS_UPDATED",before,after,reason);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordSalesOrderChange(UUID actor,String authorizationContext,UUID orderId,String action,
                                       Map<String,?> before,Map<String,?> after,String reason,UUID correlationId) {
        recordChange(actor,authorizationContext,"SALES_ORDER",orderId,action,before,after,reason,correlationId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordSupplierOfferChange(UUID actor, String authorizationContext, UUID offerId, String action,
                                          Map<String, ?> before, Map<String, ?> after, String reason) {
        recordChange(actor, authorizationContext, "SUPPLIER_OFFER", offerId, action, before, after, reason);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordPreferredOfferChange(UUID actor, String authorizationContext, UUID productId, String action,
                                          Map<String, ?> before, Map<String, ?> after, String reason) {
        recordChange(actor, authorizationContext, "PRODUCT_PREFERRED_OFFER", productId, action, before, after, reason);
    }

    private void recordChange(UUID actor, String authorizationContext, String resourceType, UUID resourceId,
                              String action, Map<String, ?> before, Map<String, ?> after, String reason) {
        recordChange(actor, authorizationContext, resourceType, resourceId, action, before, after, reason, null);
    }

    private void recordChange(UUID actor, String authorizationContext, String resourceType, UUID resourceId,
                              String action, Map<String, ?> before, Map<String, ?> after, String reason,
                              UUID correlationId) {
        try {
            jdbc.update("""
                    INSERT INTO business_audit_events(id, occurred_at, actor_employee_id, authorization_context,
                        resource_type, resource_id, action, before_values, after_values, reason, correlation_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON), CAST(? AS JSON), ?, ?)
                    """, bytes(UUID.randomUUID()), Timestamp.from(clock.instant()), bytes(actor), authorizationContext,
                    resourceType, bytes(resourceId), action, serialize(before), serialize(after), reason,
                    correlationId == null ? null : correlationId.toString());
        } catch (tools.jackson.core.JacksonException failure) {
            throw new IllegalStateException("Unable to serialize category audit values.", failure);
        }
    }

    private String serialize(Map<String, ?> values) throws tools.jackson.core.JacksonException {
        return values == null ? null : json.writeValueAsString(values);
    }

    private static byte[] bytes(UUID value) {
        return value == null ? null
                : ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
    }
}
