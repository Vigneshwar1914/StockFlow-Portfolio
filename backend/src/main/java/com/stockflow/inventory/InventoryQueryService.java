package com.stockflow.inventory;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.stockflow.employee.AuthorizationService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

/** Read-only warehouse-scoped inventory projections. */
@Service
public class InventoryQueryService {
    private final JdbcClient jdbc;
    private final AuthorizationService authorization;
    public InventoryQueryService(JdbcClient jdbc,AuthorizationService authorization){this.jdbc=jdbc;this.authorization=authorization;}

    @Transactional
    public BalancePage balances(Jwt principal,UUID warehouseId,int page,int size) {
        validatePage(page,size);authorizeWarehouse(principal,warehouseId);
        boolean costs=authorization.hasCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_READ);
        String where=warehouseId==null?"":" WHERE m.warehouse_id=?";
        Integer count=warehouseId==null?jdbc.sql("SELECT COUNT(*) FROM inventory_balances").query(Integer.class).single():
                jdbc.sql("SELECT COUNT(*) FROM inventory_balances b JOIN product_warehouse_mappings m ON m.id=b.mapping_id"+where).param(bytes(warehouseId)).query(Integer.class).single();
        String sql="SELECT m.id,m.product_id,m.warehouse_id,m.lifecycle_status,p.product_name product_name,p.sku product_sku,p.base_unit_code,"
                +"b.sellable_quantity,b.damaged_quantity,b.quarantined_quantity,b.physical_quantity,b.valuation_status,b.carrying_value,b.version balance_version,"
                +"COALESCE((SELECT SUM(r.reserved_quantity-r.dispatched_quantity-r.released_quantity) FROM inventory_reservations r WHERE r.mapping_id=m.id AND r.status='ACTIVE'),0)+"
                +"COALESCE((SELECT SUM(tr.reserved_quantity-tr.dispatched_quantity-tr.released_quantity) FROM warehouse_transfer_reservations tr WHERE tr.mapping_id=m.id AND tr.status='ACTIVE'),0) active_reserved "
                +"FROM inventory_balances b JOIN product_warehouse_mappings m ON m.id=b.mapping_id JOIN products p ON p.id=m.product_id"
                +where+" ORDER BY m.warehouse_id,m.product_id,m.id LIMIT ? OFFSET ?";
        var query=jdbc.sql(sql);
        if(warehouseId!=null) query=query.param(bytes(warehouseId));
        List<Balance> rows=query.params(size,Math.multiplyExact(page,size)).query((rs,n)->balance(rs,costs)).list();
        return new BalancePage(rows,page,size,count,(int)Math.ceil((double)count/size));
    }

    @Transactional
    public MovementPage movements(Jwt principal,UUID warehouseId,UUID mappingId,int page,int size) {
        if(warehouseId==null) throw new IllegalArgumentException("warehouseId is required for movement history.");
        validatePage(page,size);authorization.requireWarehouseRead(principal,warehouseId);
        boolean costs=authorization.hasCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_READ);
        String base=" FROM stock_movements s JOIN product_warehouse_mappings m ON m.id=s.mapping_id JOIN products p ON p.id=m.product_id WHERE m.warehouse_id=? AND (? IS NULL OR s.mapping_id=?)";
        Integer count=jdbc.sql("SELECT COUNT(*)"+base).params(bytes(warehouseId),mappingId==null?null:bytes(mappingId),mappingId==null?null:bytes(mappingId)).query(Integer.class).single();
        String sql="SELECT s.id,s.mapping_id,m.product_id,m.warehouse_id,p.product_name product_name,p.sku product_sku,p.base_unit_code,"
                +"s.sequence_number,s.movement_type,s.occurred_at,s.sellable_delta,s.damaged_delta,s.quarantined_delta,s.sellable_after,s.damaged_after,s.quarantined_after,s.valuation_status,s.carrying_value_delta,s.reason"
                +base+" ORDER BY s.occurred_at DESC,s.id DESC LIMIT ? OFFSET ?";
        List<Movement> rows=jdbc.sql(sql).params(bytes(warehouseId),mappingId==null?null:bytes(mappingId),mappingId==null?null:bytes(mappingId),size,Math.multiplyExact(page,size))
                .query((rs,n)->movement(rs,costs)).list();
        return new MovementPage(rows,page,size,count,(int)Math.ceil((double)count/size));
    }

    private void authorizeWarehouse(Jwt principal,UUID warehouseId) {
        if(warehouseId==null) authorization.requireSuperAdminGlobal(principal);
        else authorization.requireWarehouseRead(principal,warehouseId);
    }
    private static void validatePage(int page,int size){if(page<0||size<1||size>100)throw new IllegalArgumentException("page must be nonnegative and size between 1 and 100.");}
    private static Balance balance(ResultSet rs,boolean costs)throws SQLException{BigDecimal sellable=rs.getBigDecimal("sellable_quantity");return new Balance(uuid(rs.getBytes("id")),uuid(rs.getBytes("product_id")),uuid(rs.getBytes("warehouse_id")),rs.getString("lifecycle_status"),rs.getString("product_name"),rs.getString("product_sku"),rs.getString("base_unit_code"),sellable,rs.getBigDecimal("damaged_quantity"),rs.getBigDecimal("quarantined_quantity"),rs.getBigDecimal("physical_quantity"),sellable.subtract(rs.getBigDecimal("active_reserved")),"SELLABLE_MINUS_ACTIVE_RESERVATIONS",rs.getString("valuation_status"),costs?rs.getBigDecimal("carrying_value"):null,rs.getLong("balance_version"));}
    private static Movement movement(ResultSet rs,boolean costs)throws SQLException{Timestamp t=rs.getTimestamp("occurred_at");return new Movement(uuid(rs.getBytes("id")),uuid(rs.getBytes("mapping_id")),uuid(rs.getBytes("product_id")),uuid(rs.getBytes("warehouse_id")),rs.getString("product_name"),rs.getString("product_sku"),rs.getString("base_unit_code"),rs.getLong("sequence_number"),rs.getString("movement_type"),t.toInstant(),rs.getBigDecimal("sellable_delta"),rs.getBigDecimal("damaged_delta"),rs.getBigDecimal("quarantined_delta"),rs.getBigDecimal("sellable_after"),rs.getBigDecimal("damaged_after"),rs.getBigDecimal("quarantined_after"),rs.getString("valuation_status"),costs?rs.getBigDecimal("carrying_value_delta"):null,rs.getString("reason"));}
    private static byte[] bytes(UUID id){return id==null?null:ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();}
    private static UUID uuid(byte[] b){ByteBuffer x=ByteBuffer.wrap(b);return new UUID(x.getLong(),x.getLong());}

    public record BalancePage(List<Balance> content,int page,int size,int totalElements,int totalPages) { }
    public record MovementPage(List<Movement> content,int page,int size,int totalElements,int totalPages) { }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Balance(UUID mappingId,UUID productId,UUID warehouseId,String mappingStatus,String productName,String productSku,String baseUnitCode,BigDecimal sellableQuantity,
                          BigDecimal damagedQuantity,BigDecimal quarantinedQuantity,BigDecimal physicalQuantity,
                          BigDecimal availableQuantity,String availabilityBasis,String valuationStatus,BigDecimal carryingValue,long balanceVersion) {
        Balance(UUID mappingId,UUID productId,UUID warehouseId,String mappingStatus,BigDecimal sellable,BigDecimal damaged,
                BigDecimal quarantined,BigDecimal physical,BigDecimal available,String valuation,BigDecimal value) {
            this(mappingId,productId,warehouseId,mappingStatus,"","","",sellable,damaged,quarantined,physical,available,"SELLABLE_ONLY_NO_RESERVATION_SUBTRACTION",valuation,value,0L);
        }
    }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Movement(UUID id,UUID mappingId,UUID productId,UUID warehouseId,String productName,String productSku,String baseUnitCode,long sequenceNumber,String movementType,
                           java.time.Instant occurredAt,BigDecimal sellableDelta,BigDecimal damagedDelta,BigDecimal quarantinedDelta,
                           BigDecimal sellableAfter,BigDecimal damagedAfter,BigDecimal quarantinedAfter,String valuationStatus,
                           BigDecimal carryingValueDelta,String reason) { }
}
