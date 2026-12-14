package com.stockflow.supplier;

import com.stockflow.platform.audit.BusinessAuditService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Lifecycle hooks called under the product/supplier locks held by their owning master-data service. */
@Service
public class SupplierOfferDependencyService {
    private final JdbcClient jdbc;
    private final BusinessAuditService audit;
    private final Clock clock;

    public SupplierOfferDependencyService(JdbcClient jdbc,BusinessAuditService audit,Clock clock) {
        this.jdbc=jdbc;this.audit=audit;this.clock=clock;
    }

    public boolean hasProductOfferHistory(UUID productId) {
        return jdbc.sql("SELECT EXISTS(SELECT 1 FROM supplier_offers WHERE product_id=?)").param(bytes(productId)).query(Boolean.class).single();
    }

    public long countActiveSupplierOffers(UUID supplierId) {
        return jdbc.sql("SELECT COUNT(*) FROM supplier_offers WHERE supplier_id=? AND lifecycle_status='ACTIVE'").param(bytes(supplierId)).query(Long.class).single();
    }

    public void supplierSuspended(UUID supplierId,UUID actor,String context,String reason) {
        List<OfferDependency> rows=jdbc.sql("SELECT id,product_id,lifecycle_status,version FROM supplier_offers WHERE supplier_id=? AND lifecycle_status='ACTIVE' ORDER BY product_id,id FOR UPDATE")
                .param(bytes(supplierId)).query((rs,n)->new OfferDependency(uuid(rs.getBytes(1)),uuid(rs.getBytes(2)),rs.getString(3),rs.getLong(4))).list();
        for(OfferDependency row:rows) {
            Map<String,Object> before=Map.of("status",row.status(),"version",row.version());
            jdbc.sql("UPDATE supplier_offers SET lifecycle_status='INACTIVE',lifecycle_reason=?,version=version+1 WHERE id=? AND version=?")
                    .params(reason,bytes(row.id()),row.version()).update();
            Map<String,Object> after=Map.of("status","INACTIVE","version",row.version()+1,"reason",reason);
            audit.recordSupplierOfferChange(actor,context,row.id(),"SUPPLIER_SUSPENDED",before,after,reason);
            invalidatePreference(row.productId(),row.id(),actor,context,reason);
        }
    }

    public void productDeactivated(UUID productId,UUID actor,String context,String reason) {
        invalidateProductPreference(productId,actor,context,reason);
    }

    public void productTaxBecameUnconfigured(UUID productId,UUID actor,String context,String reason) {
        invalidateProductPreference(productId,actor,context,reason);
    }

    public void productArchived(UUID productId,UUID actor,String context,String reason) {
        List<OfferDependency> rows=jdbc.sql("SELECT id,product_id,lifecycle_status,version FROM supplier_offers WHERE product_id=? AND lifecycle_status='ACTIVE' ORDER BY supplier_id,id FOR UPDATE")
                .param(bytes(productId)).query((rs,n)->new OfferDependency(uuid(rs.getBytes(1)),uuid(rs.getBytes(2)),rs.getString(3),rs.getLong(4))).list();
        for(OfferDependency row:rows) {
            Map<String,Object> before=Map.of("status",row.status(),"version",row.version());
            jdbc.sql("UPDATE supplier_offers SET lifecycle_status='INACTIVE',lifecycle_reason=?,version=version+1 WHERE id=? AND version=?")
                    .params(reason,bytes(row.id()),row.version()).update();
            audit.recordSupplierOfferChange(actor,context,row.id(),"PRODUCT_ARCHIVED",before,Map.of("status","INACTIVE","version",row.version()+1),reason);
        }
        invalidateProductPreference(productId,actor,context,reason);
    }

    public void conversionChanged(UUID productId,UUID conversionId,UUID actor,String context,String reason) {
        List<OfferDependency> rows=jdbc.sql("SELECT id,product_id,lifecycle_status,version FROM supplier_offers WHERE product_id=? AND conversion_id=? AND lifecycle_status='ACTIVE' ORDER BY supplier_id,id FOR UPDATE")
                .params(bytes(productId),bytes(conversionId)).query((rs,n)->new OfferDependency(uuid(rs.getBytes(1)),uuid(rs.getBytes(2)),rs.getString(3),rs.getLong(4))).list();
        for(OfferDependency row:rows) {
            Map<String,Object> before=Map.of("status",row.status(),"version",row.version(),"conversionId",conversionId.toString());
            jdbc.sql("UPDATE supplier_offers SET lifecycle_status='INACTIVE',lifecycle_reason=?,version=version+1 WHERE id=? AND version=?")
                    .params(reason,bytes(row.id()),row.version()).update();
            audit.recordSupplierOfferChange(actor,context,row.id(),"CONVERSION_CHANGED",before,Map.of("status","INACTIVE","version",row.version()+1,"conversionId",conversionId.toString()),reason);
            invalidatePreference(row.productId(),row.id(),actor,context,reason);
        }
    }

    private void invalidateProductPreference(UUID productId,UUID actor,String context,String reason) {
        Preferred pref=jdbc.sql("SELECT offer_id,selection_version,active FROM product_preferred_offers WHERE product_id=? FOR UPDATE")
                .param(bytes(productId)).query((rs,n)->new Preferred(uuid(rs.getBytes(1)),rs.getLong(2),rs.getBoolean(3))).optional().orElse(null);
        if(pref!=null && pref.active()) invalidatePreference(productId,pref.offerId(),actor,context,reason,pref.version());
    }

    private void invalidatePreference(UUID productId,UUID offerId,UUID actor,String context,String reason) {
        Preferred pref=jdbc.sql("SELECT offer_id,selection_version,active FROM product_preferred_offers WHERE product_id=? FOR UPDATE")
                .param(bytes(productId)).query((rs,n)->new Preferred(uuid(rs.getBytes(1)),rs.getLong(2),rs.getBoolean(3))).optional().orElse(null);
        if(pref!=null && pref.active() && pref.offerId().equals(offerId)) invalidatePreference(productId,offerId,actor,context,reason,pref.version());
    }

    private void invalidatePreference(UUID productId,UUID offerId,UUID actor,String context,String reason,long version) {
        Timestamp now=Timestamp.from(clock.instant());
        jdbc.sql("UPDATE product_preferred_offers SET active=FALSE,selection_version=selection_version+1,invalidated_at=?,invalidation_reason=? WHERE product_id=? AND selection_version=? AND active=TRUE")
                .params(now,reason,bytes(productId),version).update();
        jdbc.sql("INSERT INTO product_preferred_offer_history(id,product_id,previous_offer_id,new_offer_id,actor_employee_id,action,reason,occurred_at) VALUES(?,?,?,NULL,?,'INVALIDATED',?,?)")
                .params(bytes(UUID.randomUUID()),bytes(productId),bytes(offerId),bytes(actor),reason,now).update();
        audit.recordPreferredOfferChange(actor,context,productId,"INVALIDATED",Map.of("offerId",offerId.toString(),"selectionVersion",version,"active",true),Map.of("offerId",offerId.toString(),"active",false),reason);
    }

    private static byte[] bytes(UUID id) { return java.nio.ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    private static UUID uuid(byte[] b) { java.nio.ByteBuffer x=java.nio.ByteBuffer.wrap(b);return new UUID(x.getLong(),x.getLong()); }
    private record OfferDependency(UUID id,UUID productId,String status,long version) { }
    private record Preferred(UUID offerId,long version,boolean active) { }
}
