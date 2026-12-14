package com.stockflow.procurement;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.stockflow.auth.AuthenticationSessionService;
import com.stockflow.catalogue.QuantityClassification;
import com.stockflow.catalogue.QuantityRules;
import com.stockflow.employee.AuthorizationService;
import com.stockflow.inventory.InventoryPostingService;
import com.stockflow.inventory.WeightedAverageCosting;
import com.stockflow.platform.audit.BusinessAuditService;
import com.stockflow.supplier.PurchaseQuantityCalculator;
import com.stockflow.supplier.SupplierOfferService;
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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Purchase-order approval and goods receipt. Receipt, stock, and audit rows commit together. */
@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class PurchaseOrderService {
    private static final Duration REAUTH_WINDOW=Duration.ofMinutes(5);
    private static final BigDecimal ZERO=BigDecimal.ZERO;
    private static final BigDecimal MAX=new BigDecimal("9999999999999.999999");
    private final JdbcClient jdbc;
    private final AuthorizationService authorization;
    private final AuthenticationSessionService sessions;
    private final SupplierOfferService supplierOffers;
    private final InventoryPostingService posting;
    private final BusinessAuditService audit;
    private final Clock clock;

    public PurchaseOrderService(JdbcClient jdbc,AuthorizationService authorization,AuthenticationSessionService sessions,
                                SupplierOfferService supplierOffers,InventoryPostingService posting,
                                BusinessAuditService audit,Clock clock) {
        this.jdbc=jdbc;this.authorization=authorization;this.sessions=sessions;this.supplierOffers=supplierOffers;
        this.posting=posting;this.audit=audit;this.clock=clock;
    }

    @Transactional
    public PurchaseOrderResponse create(Jwt principal,CreateCommand command) {
        UUID actor=authorization.requireCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_MANAGE);
        String context=authorization.globalAuthorizationContext(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_MANAGE);
        validateCreate(command,clock);
        Integer duplicate=jdbc.sql("SELECT COUNT(*) FROM purchase_orders WHERE idempotency_key=?").param(bytes(command.idempotencyKey())).query(Integer.class).single();
        if(duplicate>0) throw conflict("Purchase-order idempotency key has already been used.");
        Supplier supplier=jdbc.sql("SELECT lifecycle_status FROM suppliers WHERE id=?").param(bytes(command.supplierId())).query((rs,n)->new Supplier(rs.getString(1))).optional().orElseThrow(PurchaseOrderService::notFound);
        if(!supplier.status().equals("ACTIVE")) throw conflict("Purchase orders require an active supplier.");
        Warehouse warehouse=jdbc.sql("SELECT lifecycle_status,allow_new_procurement FROM warehouses WHERE id=?").param(bytes(command.warehouseId()))
                .query((rs,n)->new Warehouse(rs.getString(1),rs.getBoolean(2))).optional().orElseThrow(PurchaseOrderService::notFound);
        if(!warehouse.status().equals("ACTIVE")||!warehouse.procurementAllowed()) throw conflict("Warehouse lifecycle or procurement controls block a new purchase order.");

        List<LineDraft> drafts=new ArrayList<>();
        for(LineCommand item:command.lines()) {
            Offer offer=offer(item.offerId());
            if(!offer.supplierId().equals(command.supplierId())) throw conflict("Each supplier offer must belong to the purchase-order supplier.");
            BigDecimal quantity=quantity(item.quantity(),"Ordered quantity");
            BigDecimal baseQuantity=exactBase(quantity.multiply(offer.factor()));
            if(!supplierOffers.isEligibleForPurchase(principal,offer.id(),baseQuantity)) throw conflict("Supplier offer is not currently eligible for purchase.");
            validateOfferQuantity(quantity,offer);
            Mapping mapping=jdbc.sql("SELECT id,lifecycle_status FROM product_warehouse_mappings WHERE product_id=? AND warehouse_id=?")
                    .params(bytes(offer.productId()),bytes(command.warehouseId())).query((rs,n)->new Mapping(uuid(rs.getBytes(1)),rs.getString(2)))
                    .optional().orElseThrow(()->conflict("Product requires an enabled mapping at the purchase warehouse."));
            if(!mapping.status().equals("ENABLED")) throw conflict("Purchase orders require an enabled product-warehouse mapping.");
            if(item.discountPercent()==null||item.discountPercent().signum()<0||item.discountPercent().compareTo(new BigDecimal("100"))>0
                    ||item.discountPercent().stripTrailingZeros().scale()>4)
                throw new IllegalArgumentException("Discount percent must be between 0 and 100.");
            if(drafts.stream().anyMatch(existing->existing.product().equals(offer.productId())))
                throw new IllegalArgumentException("A product may appear only once in a purchase order.");
            PurchaseOrderCalculations.LineAmounts amounts=PurchaseOrderCalculations.line(quantity,offer.price(),offer.priceBasis(),
                    item.discountPercent(),offer.gstRate(),offer.factor());
            drafts.add(new LineDraft(UUID.randomUUID(),offer.productId(),mapping.id(),offer.id(),offer.quotationId(),offer.unit(),offer.factor(),
                    quantity,offer.price(),offer.priceBasis(),item.discountPercent(),offer.gstRate(),amounts));
        }
        PurchaseOrderCalculations.Totals totals=PurchaseOrderCalculations.total(drafts.stream().map(LineDraft::amounts).toList());
        UUID id=UUID.randomUUID();Instant now=clock.instant();String number="PO-"+id.toString().replace("-","").substring(0,12).toUpperCase(java.util.Locale.ROOT);
        jdbc.sql("INSERT INTO purchase_orders(id,order_number,idempotency_key,supplier_id,warehouse_id,status,expected_delivery_date,currency,net_total,tax_total,order_total,created_by,reason,created_at) VALUES(?,?,?,?,?,'DRAFT',?,'INR',?,?,?,?,?,?)")
                .params(bytes(id),number,bytes(command.idempotencyKey()),bytes(command.supplierId()),bytes(command.warehouseId()),Date.valueOf(command.expectedDeliveryDate()),
                        totals.netAmount(),totals.taxAmount(),totals.totalAmount(),bytes(actor),command.reason().strip(),Timestamp.from(now)).update();
        for(LineDraft line:drafts) insertLine(id,line);
        audit.recordPurchaseOrderChange(actor,context,id,"PURCHASE_ORDER_CREATED",null,orderAuditValues(number,"DRAFT",totals),command.reason().strip(),UUID.randomUUID());
        return response(id,canReadCost(principal));
    }

    @Transactional
    public PurchaseOrderResponse submit(Jwt principal,UUID id,VersionedAction action) {
        UUID actor=authorization.requireCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_MANAGE);
        String context=authorization.globalAuthorizationContext(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_MANAGE);
        validateAction(action,"Submission");Order order=lockOrder(id);
        requireVersion(order,action.expectedVersion());
        if(!order.status().equals("DRAFT")) throw conflict("Only a draft purchase order can be submitted.");
        revalidateSnapshots(principal,order);
        Timestamp submitted=Timestamp.from(clock.instant());
        jdbc.sql("UPDATE purchase_orders SET status='PENDING_APPROVAL',submitted_at=?,version=version+1 WHERE id=? AND version=?")
                .params(submitted,bytes(id),order.version()).update();
        audit.recordPurchaseOrderChange(actor,context,id,"PURCHASE_ORDER_SUBMITTED",Map.of("status","DRAFT"),Map.of("status","PENDING_APPROVAL"),action.reason().strip(),null);
        return response(id,canReadCost(principal));
    }

    @Transactional
    public PurchaseOrderResponse decide(Jwt principal,UUID id,Decision decision) {
        if(decision==null||decision.expectedVersion()<0||decision.reason()==null||decision.reason().isBlank()||decision.reason().strip().length()>1000)
            throw new IllegalArgumentException("A decision, expected version and reason up to 1000 characters are required.");
        UUID reviewer=recentSuperAdmin(principal);Order order=lockOrder(id);
        requireVersion(order,decision.expectedVersion());
        if(!order.status().equals("PENDING_APPROVAL")) throw conflict("Purchase order is no longer awaiting approval.");
        if(reviewer.equals(order.creator())) throw new AccessDeniedException("The purchase-order creator cannot approve their own order.");
        String outcome=decision.outcome()==null?"":decision.outcome().strip().toUpperCase(java.util.Locale.ROOT);
        if(!List.of("APPROVED","REJECTED").contains(outcome)) throw new IllegalArgumentException("Decision must be APPROVED or REJECTED.");
        jdbc.sql("UPDATE purchase_orders SET status=?,reviewer_employee_id=?,decision_reason=?,decided_at=?,version=version+1 WHERE id=? AND version=?")
                .params(outcome,bytes(reviewer),decision.reason().strip(),Timestamp.from(clock.instant()),bytes(id),order.version()).update();
        audit.recordPurchaseOrderChange(reviewer,"SUPER_ADMIN:GLOBAL",id,"PURCHASE_ORDER_"+outcome,
                Map.of("status","PENDING_APPROVAL"),Map.of("status",outcome),decision.reason().strip(),null);
        return response(id,canReadCost(principal));
    }

    @Transactional
    public PurchaseOrderResponse cancel(Jwt principal,UUID id,VersionedAction action) {
        UUID actor=authorization.requireCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_MANAGE);
        String context=authorization.globalAuthorizationContext(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_MANAGE);
        validateAction(action,"Cancellation");Order order=lockOrder(id);requireVersion(order,action.expectedVersion());
        if(!List.of("DRAFT","REJECTED","APPROVED").contains(order.status())) throw conflict("Purchase order cannot be cancelled in its current status.");
        BigDecimal received=jdbc.sql("SELECT COALESCE(SUM(fulfilled_quantity),0) FROM purchase_order_lines WHERE purchase_order_id=?").param(bytes(id)).query(BigDecimal.class).single();
        if(received.signum()!=0) throw conflict("A purchase order with posted receipts cannot be cancelled.");
        jdbc.sql("UPDATE purchase_orders SET status='CANCELLED',cancel_reason=?,version=version+1 WHERE id=? AND version=?")
                .params(action.reason().strip(),bytes(id),order.version()).update();
        audit.recordPurchaseOrderChange(actor,context,id,"PURCHASE_ORDER_CANCELLED",Map.of("status",order.status()),Map.of("status","CANCELLED"),action.reason().strip(),null);
        return response(id,canReadCost(principal));
    }

    @Transactional
    public PurchaseOrderResponse get(Jwt principal,UUID id) {
        Order order=readOrder(id);authorizeRead(principal,order);return response(id,canReadCost(principal));
    }

    @Transactional
    public PurchaseOrderPage list(Jwt principal,UUID warehouseId,UUID supplierId,String status,int page,int size) {
        validatePage(page,size);if(warehouseId==null) authorization.requireCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_READ);
        else authorizeWarehouseOrCost(principal,warehouseId);
        String normalized=status==null?null:status.strip().toUpperCase(java.util.Locale.ROOT);
        if(normalized!=null&&!List.of("DRAFT","PENDING_APPROVAL","APPROVED","REJECTED","PARTIALLY_RECEIVED","RECEIVED","CANCELLED").contains(normalized))
            throw new IllegalArgumentException("Unknown purchase-order status.");
        StringBuilder where=new StringBuilder(" WHERE (? IS NULL OR warehouse_id=?) AND (? IS NULL OR supplier_id=?) AND (? IS NULL OR status=?)");
        Integer count=jdbc.sql("SELECT COUNT(*) FROM purchase_orders"+where).params(warehouseId==null?null:bytes(warehouseId),warehouseId==null?null:bytes(warehouseId),
                supplierId==null?null:bytes(supplierId),supplierId==null?null:bytes(supplierId),normalized,normalized).query(Integer.class).single();
        List<UUID> ids=jdbc.sql("SELECT id FROM purchase_orders"+where+" ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?")
                .params(warehouseId==null?null:bytes(warehouseId),warehouseId==null?null:bytes(warehouseId),supplierId==null?null:bytes(supplierId),
                        supplierId==null?null:bytes(supplierId),normalized,normalized,size,Math.multiplyExact(page,size)).query((rs,n)->uuid(rs.getBytes(1))).list();
        boolean costs=canReadCost(principal);List<PurchaseOrderResponse> content=ids.stream().map(id->response(id,costs)).toList();
        return new PurchaseOrderPage(content,page,size,count,(int)Math.ceil((double)count/size));
    }

    @Transactional
    public GoodsReceiptResponse receive(Jwt principal,ReceiptCommand command) {
        validateReceipt(command);
        Order peek=readOrder(command.purchaseOrderId());
        UUID actor=authorization.requireWarehouseInventoryManagerWrite(principal,peek.warehouse());
        Order order=lockOrder(command.purchaseOrderId());
        if(!order.warehouse().equals(peek.warehouse())) throw conflict("Purchase-order warehouse changed; reload and retry.");
        String fingerprint=fingerprint(command);
        Receipt prior=receiptByKey(command.idempotencyKey());
        if(prior!=null) {
            if(!prior.order().equals(order.id())||!prior.actor().equals(actor)||!prior.fingerprint().equals(fingerprint))
                throw conflict("Goods-receipt idempotency key was used for a different receipt.");
            return receiptResponse(prior.id());
        }
        requireVersion(order,command.expectedOrderVersion());
        if(!List.of("APPROVED","PARTIALLY_RECEIVED").contains(order.status())) throw conflict("Goods can be received only against an approved, open purchase order.");
        Warehouse warehouse=jdbc.sql("SELECT lifecycle_status,safety_restriction,suspension_category FROM warehouses WHERE id=?")
                .param(bytes(order.warehouse())).query((rs,n)->new Warehouse(rs.getString(1),true,rs.getString(2),rs.getString(3))).optional().orElseThrow(PurchaseOrderService::notFound);
        if(!warehouse.status().equals("ACTIVE")||"SAFETY".equals(warehouse.safety())||"SAFETY".equals(warehouse.suspension()))
            throw conflict("Warehouse lifecycle or safety restrictions block physical goods receipt.");
        Map<UUID,ReceiptLineCommand> unique=new LinkedHashMap<>();
        command.lines().stream().sorted(Comparator.comparing(x->x.purchaseOrderLineId().toString())).forEach(line->{
            if(unique.put(line.purchaseOrderLineId(),line)!=null) throw new IllegalArgumentException("A purchase-order line may appear only once in a receipt.");
        });
        List<PurchaseLine> locked=new ArrayList<>();for(UUID lineId:unique.keySet()) locked.add(lockLine(order.id(),lineId));
        for(PurchaseLine line:locked) validateReceiptLine(unique.get(line.id()),line);

        UUID id=UUID.randomUUID(),correlation=UUID.randomUUID();Instant now=clock.instant();
        String number="GRN-"+id.toString().replace("-","").substring(0,12).toUpperCase(java.util.Locale.ROOT);
        jdbc.sql("INSERT INTO goods_receipts(id,receipt_number,purchase_order_id,warehouse_id,idempotency_key,request_fingerprint,status,received_by,reason,correlation_id,received_at) VALUES(?,?,?,?,?,?,'POSTED',?,?,?,?)")
                .params(bytes(id),number,bytes(order.id()),bytes(order.warehouse()),bytes(command.idempotencyKey()),fingerprint,bytes(actor),command.reason().strip(),bytes(correlation),Timestamp.from(now)).update();
        UUID source=UUID.randomUUID();jdbc.sql("INSERT INTO inventory_source_documents(id,document_type,document_id) VALUES(?,'GOODS_RECEIPT',?)").params(bytes(source),bytes(id)).update();
        for(PurchaseLine line:locked) {
            ReceiptLineCommand received=unique.get(line.id());
            UUID receiptLine=UUID.randomUUID(),movementId=null;
            BigDecimal acceptedBase=exactBase(received.acceptedQuantity().multiply(line.factor()));
            BigDecimal damagedBase=exactBase(received.damagedQuantity().multiply(line.factor()));
            BigDecimal ownedBase=acceptedBase.add(damagedBase);
            jdbc.sql("INSERT INTO goods_receipt_lines(id,goods_receipt_id,purchase_order_line_id,delivered_quantity,accepted_quantity,damaged_quantity,rejected_quantity) VALUES(?,?,?,?,?,?,?)")
                    .params(bytes(receiptLine),bytes(id),bytes(line.id()),received.deliveredQuantity(),received.acceptedQuantity(),received.damagedQuantity(),received.rejectedQuantity()).update();
            BigDecimal fulfilled=received.acceptedQuantity().add(received.damagedQuantity());
            jdbc.sql("UPDATE purchase_order_lines SET fulfilled_quantity=fulfilled_quantity+?,version=version+1 WHERE id=? AND version=?")
                    .params(fulfilled,bytes(line.id()),line.version()).update();
            if(ownedBase.signum()>0) {
                Balance balance=jdbc.sql("SELECT physical_quantity,valuation_status,carrying_value,version FROM inventory_balances WHERE mapping_id=?")
                        .param(bytes(line.mapping())).query((rs,n)->new Balance(rs.getBigDecimal(1),rs.getString(2),rs.getBigDecimal(3),rs.getLong(4)))
                        .optional().orElseThrow(()->conflict("Purchase-order mapping has no inventory balance."));
                if(balance.valuationStatus().equals("UNVALUED")&&balance.physical().signum()!=0)
                    throw conflict("Existing stock has no carrying value; resolve inventory valuation before receiving purchases.");
                WeightedAverageCosting.Valuation value=WeightedAverageCosting.receive(balance.physical(),balance.value(),ownedBase,line.baseUnitCost());
                UUID key=UUID.nameUUIDFromBytes((id+":"+line.id()).getBytes(StandardCharsets.UTF_8));
                var movement=posting.post(principal,new InventoryPostingService.PostingCommand(line.mapping(),order.warehouse(),key,source,
                        InventoryPostingService.MovementType.RECEIPT,balance.version(),acceptedBase,damagedBase,ZERO,value.valueDelta(),correlation,null,command.reason().strip()));
                movementId=movement.id();
                jdbc.sql("UPDATE goods_receipt_lines SET stock_movement_id=? WHERE id=?").params(bytes(movementId),bytes(receiptLine)).update();
            }
        }
        BigDecimal outstanding=jdbc.sql("SELECT COALESCE(SUM(ordered_quantity-fulfilled_quantity),0) FROM purchase_order_lines WHERE purchase_order_id=?")
                .param(bytes(order.id())).query(BigDecimal.class).single();
        String next=outstanding.signum()==0?"RECEIVED":"PARTIALLY_RECEIVED";
        jdbc.sql("UPDATE purchase_orders SET status=?,version=version+1 WHERE id=? AND version=?").params(next,bytes(order.id()),order.version()).update();
        String context="WAREHOUSE:INVENTORY_MANAGER";
        audit.recordGoodsReceiptChange(actor,context,id,"GOODS_RECEIPT_POSTED",null,Map.of("purchaseOrderId",order.id().toString(),"lineCount",locked.size(),"status","POSTED"),command.reason().strip(),correlation);
        audit.recordPurchaseOrderChange(actor,context,order.id(),"PURCHASE_ORDER_RECEIVED",Map.of("status",order.status()),Map.of("status",next),command.reason().strip(),correlation);
        return receiptResponse(id);
    }

    @Transactional
    public GoodsReceiptResponse getReceipt(Jwt principal,UUID id) {
        Receipt receipt=readReceipt(id);authorization.requireWarehouseRead(principal,receipt.warehouse());return receiptResponse(id);
    }

    @Transactional
    public ReceiptPage listReceipts(Jwt principal,UUID warehouseId,UUID purchaseOrderId,int page,int size) {
        validatePage(page,size);if(warehouseId==null) authorization.requireCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_READ);
        else authorizeWarehouseOrCost(principal,warehouseId);
        String filter=" WHERE (? IS NULL OR warehouse_id=?) AND (? IS NULL OR purchase_order_id=?)";
        Integer count=jdbc.sql("SELECT COUNT(*) FROM goods_receipts"+filter).params(warehouseId==null?null:bytes(warehouseId),warehouseId==null?null:bytes(warehouseId),
                purchaseOrderId==null?null:bytes(purchaseOrderId),purchaseOrderId==null?null:bytes(purchaseOrderId)).query(Integer.class).single();
        List<UUID> ids=jdbc.sql("SELECT id FROM goods_receipts"+filter+" ORDER BY received_at DESC,id DESC LIMIT ? OFFSET ?")
                .params(warehouseId==null?null:bytes(warehouseId),warehouseId==null?null:bytes(warehouseId),purchaseOrderId==null?null:bytes(purchaseOrderId),
                        purchaseOrderId==null?null:bytes(purchaseOrderId),size,Math.multiplyExact(page,size)).query((rs,n)->uuid(rs.getBytes(1))).list();
        return new ReceiptPage(ids.stream().map(this::receiptResponse).toList(),page,size,count,(int)Math.ceil((double)count/size));
    }

    private void revalidateSnapshots(Jwt principal,Order order) {
        Supplier supplier=jdbc.sql("SELECT lifecycle_status FROM suppliers WHERE id=?").param(bytes(order.supplier())).query((rs,n)->new Supplier(rs.getString(1))).single();
        if(!supplier.status().equals("ACTIVE")) throw conflict("Supplier is no longer active.");
        Warehouse warehouse=jdbc.sql("SELECT lifecycle_status,allow_new_procurement FROM warehouses WHERE id=?").param(bytes(order.warehouse()))
                .query((rs,n)->new Warehouse(rs.getString(1),rs.getBoolean(2))).single();
        if(!warehouse.status().equals("ACTIVE")||!warehouse.procurementAllowed()) throw conflict("Warehouse no longer permits procurement.");
        for(PurchaseLine line:lines(order.id())) {
            Offer offer=offer(line.offer());
            if(!offer.quotationId().equals(line.quotation())||offer.factor().compareTo(line.factor())!=0
                    ||!supplierOffers.isEligibleForPurchase(principal,line.offer(),line.ordered().multiply(line.factor())))
                throw conflict("An offer, quotation, conversion, product, or tax configuration changed; refresh the draft and create a new order.");
            Integer enabled=jdbc.sql("SELECT COUNT(*) FROM product_warehouse_mappings WHERE id=? AND lifecycle_status='ENABLED'")
                    .param(bytes(line.mapping())).query(Integer.class).single();
            if(enabled!=1) throw conflict("A purchase-order product mapping is no longer enabled.");
        }
    }

    private void validateReceiptLine(ReceiptLineCommand command,PurchaseLine line) {
        if(command==null||command.deliveredQuantity()==null||command.acceptedQuantity()==null||command.damagedQuantity()==null||command.rejectedQuantity()==null)
            throw new IllegalArgumentException("Delivered, accepted, damaged and rejected quantities are required.");
        BigDecimal delivered=quantity(command.deliveredQuantity(),"Delivered quantity");
        BigDecimal accepted=nonnegative(command.acceptedQuantity(),"Accepted quantity");
        BigDecimal damaged=nonnegative(command.damagedQuantity(),"Damaged quantity");
        BigDecimal rejected=nonnegative(command.rejectedQuantity(),"Rejected quantity");
        if(accepted.add(damaged).add(rejected).compareTo(delivered)!=0) throw new IllegalArgumentException("Delivered quantity must equal accepted, damaged and rejected quantities combined.");
        if(accepted.add(damaged).compareTo(line.outstanding())>0) throw conflict("Accepted and damaged quantities cannot exceed the outstanding purchase-order quantity.");
        QuantityRules.requireValid(accepted.add(damaged),line.classification());
        QuantityRules.requireValid(delivered,line.purchaseClassification());
    }

    private void validateOfferQuantity(BigDecimal quantity,Offer offer) {
        QuantityRules.requireValid(quantity,offer.purchaseClassification());
        PurchaseQuantityCalculator.Result recommendation=PurchaseQuantityCalculator.calculate(quantity.multiply(offer.factor()),offer.factor(),offer.minimum(),offer.increment(),offer.baseClassification(),offer.purchaseClassification());
        if(recommendation.recommendedPurchaseQuantity().compareTo(quantity)!=0) throw new IllegalArgumentException("Ordered quantity must meet the supplier offer minimum and increment.");
    }

    private Offer offer(UUID id) {
        return jdbc.sql("""
                SELECT o.id,o.supplier_id,o.product_id,o.purchase_unit_code,o.conversion_factor_snapshot,o.minimum_order_quantity,o.order_increment,
                       o.lifecycle_status,o.current_quotation_id,q.price_per_purchase_unit,q.price_basis,q.quotation_status,q.expires_at,
                       p.base_unit_code,p.gst_rate,p.tax_treatment,p.lifecycle_status,
                       bu.quantity_classification,pu.quantity_classification
                FROM supplier_offers o JOIN products p ON p.id=o.product_id
                JOIN units_of_measure bu ON bu.unit_code=p.base_unit_code
                JOIN units_of_measure pu ON pu.unit_code=o.purchase_unit_code
                LEFT JOIN supplier_quotations q ON q.id=o.current_quotation_id AND q.offer_id=o.id
                WHERE o.id=?
                """).param(bytes(id)).query((rs,n)->new Offer(uuid(rs.getBytes(1)),uuid(rs.getBytes(2)),uuid(rs.getBytes(3)),rs.getString(4),
                rs.getBigDecimal(5),rs.getBigDecimal(6),rs.getBigDecimal(7),rs.getString(8),uuid(rs.getBytes(9)),rs.getBigDecimal(10),rs.getString(11),
                rs.getString(12),rs.getTimestamp(13)==null?null:rs.getTimestamp(13).toInstant(),rs.getString(14),
                rs.getBigDecimal(15)==null?null:rs.getBigDecimal(15),rs.getString(16),rs.getString(17),QuantityClassification.valueOf(rs.getString(18)),
                QuantityClassification.valueOf(rs.getString(19)))).optional().orElseThrow(PurchaseOrderService::notFound);
    }

    private void insertLine(UUID orderId,LineDraft line) {
        var a=line.amounts();
        jdbc.sql("INSERT INTO purchase_order_lines(id,purchase_order_id,product_id,mapping_id,offer_id,quotation_id,purchase_unit_code,conversion_factor_snapshot,ordered_quantity,quoted_unit_price,price_basis,discount_percent,gst_rate,unit_cost_base,net_amount,tax_amount,line_total) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")
                .params(bytes(line.id()),bytes(orderId),bytes(line.product()),bytes(line.mapping()),bytes(line.offer()),bytes(line.quotation()),line.unit(),line.factor(),line.quantity(),
                        line.price(),line.priceBasis(),line.discount(),line.gstRate(),a.baseUnitCost(),a.netAmount(),a.taxAmount(),a.totalAmount()).update();
    }

    private PurchaseOrderResponse response(UUID id,boolean costs) {
        Order order=readOrder(id);List<PurchaseLineResponse> lines=lines(id).stream().map(line->new PurchaseLineResponse(line.id(),line.product(),line.sku(),line.productName(),line.mapping(),line.offer(),
                line.quotation(),line.unit(),line.factor(),line.ordered(),line.fulfilled(),line.outstanding(),costs?line.price():null,line.priceBasis(),costs?line.discount():null,
                costs?line.gstRate():null,costs?line.baseUnitCost():null,costs?line.netAmount():null,costs?line.taxAmount():null,costs?line.total():null,line.version())).toList();
        return new PurchaseOrderResponse(order.id(),order.number(),order.supplier(),order.supplierName(),order.warehouse(),order.status(),order.deliveryDate(),order.currency(),
                costs?order.netTotal():null,costs?order.taxTotal():null,costs?order.total():null,order.creator(),order.reviewer(),order.reason(),order.decisionReason(),order.cancelReason(),
                order.createdAt(),order.submittedAt(),order.decidedAt(),order.version(),lines);
    }

    private Order readOrder(UUID id) {
        return jdbc.sql("SELECT o.id,o.order_number,o.supplier_id,s.legal_name,o.warehouse_id,o.status,o.expected_delivery_date,o.currency,o.net_total,o.tax_total,o.order_total,o.created_by,o.reviewer_employee_id,o.reason,o.decision_reason,o.cancel_reason,o.created_at,o.submitted_at,o.decided_at,o.version FROM purchase_orders o JOIN suppliers s ON s.id=o.supplier_id WHERE o.id=?")
                .param(bytes(id)).query(PurchaseOrderService::orderRow).optional().orElseThrow(PurchaseOrderService::notFound);
    }
    private Order lockOrder(UUID id) {
        return jdbc.sql("SELECT o.id,o.order_number,o.supplier_id,s.legal_name,o.warehouse_id,o.status,o.expected_delivery_date,o.currency,o.net_total,o.tax_total,o.order_total,o.created_by,o.reviewer_employee_id,o.reason,o.decision_reason,o.cancel_reason,o.created_at,o.submitted_at,o.decided_at,o.version FROM purchase_orders o JOIN suppliers s ON s.id=o.supplier_id WHERE o.id=? FOR UPDATE")
                .param(bytes(id)).query(PurchaseOrderService::orderRow).optional().orElseThrow(PurchaseOrderService::notFound);
    }
    private List<PurchaseLine> lines(UUID orderId) {
        return jdbc.sql("SELECT l.id,l.product_id,p.sku,p.product_name,l.mapping_id,l.offer_id,l.quotation_id,l.purchase_unit_code,l.conversion_factor_snapshot,l.ordered_quantity,l.fulfilled_quantity,l.quoted_unit_price,l.price_basis,l.discount_percent,l.gst_rate,l.unit_cost_base,l.net_amount,l.tax_amount,l.line_total,l.version,bu.quantity_classification,pu.quantity_classification FROM purchase_order_lines l JOIN products p ON p.id=l.product_id JOIN units_of_measure bu ON bu.unit_code=p.base_unit_code JOIN units_of_measure pu ON pu.unit_code=l.purchase_unit_code WHERE l.purchase_order_id=? ORDER BY l.id")
                .param(bytes(orderId)).query((rs,n)->lineRow(rs)).list();
    }
    private PurchaseLine lockLine(UUID orderId,UUID lineId) {
        return jdbc.sql("SELECT l.id,l.product_id,p.sku,p.product_name,l.mapping_id,l.offer_id,l.quotation_id,l.purchase_unit_code,l.conversion_factor_snapshot,l.ordered_quantity,l.fulfilled_quantity,l.quoted_unit_price,l.price_basis,l.discount_percent,l.gst_rate,l.unit_cost_base,l.net_amount,l.tax_amount,l.line_total,l.version,bu.quantity_classification,pu.quantity_classification FROM purchase_order_lines l JOIN products p ON p.id=l.product_id JOIN units_of_measure bu ON bu.unit_code=p.base_unit_code JOIN units_of_measure pu ON pu.unit_code=l.purchase_unit_code WHERE l.purchase_order_id=? AND l.id=? FOR UPDATE")
                .params(bytes(orderId),bytes(lineId)).query((rs,n)->lineRow(rs)).optional().orElseThrow(PurchaseOrderService::notFound);
    }
    private Receipt receiptByKey(UUID key) {
        return jdbc.sql("SELECT id,purchase_order_id,warehouse_id,received_by,request_fingerprint,received_at FROM goods_receipts WHERE idempotency_key=?")
                .param(bytes(key)).query(PurchaseOrderService::receiptRow).optional().orElse(null);
    }
    private Receipt readReceipt(UUID id) {
        return jdbc.sql("SELECT id,purchase_order_id,warehouse_id,received_by,request_fingerprint,received_at FROM goods_receipts WHERE id=?")
                .param(bytes(id)).query(PurchaseOrderService::receiptRow).optional().orElseThrow(PurchaseOrderService::notFound);
    }
    private GoodsReceiptResponse receiptResponse(UUID id) {
        Receipt receipt=readReceipt(id);
        List<GoodsReceiptLineResponse> lines=jdbc.sql("SELECT l.id,l.purchase_order_line_id,p.product_id,pr.sku,pr.product_name,l.delivered_quantity,l.accepted_quantity,l.damaged_quantity,l.rejected_quantity,l.stock_movement_id FROM goods_receipt_lines l JOIN purchase_order_lines p ON p.id=l.purchase_order_line_id JOIN products pr ON pr.id=p.product_id WHERE l.goods_receipt_id=? ORDER BY l.id")
                .param(bytes(id)).query((rs,n)->new GoodsReceiptLineResponse(uuid(rs.getBytes(1)),uuid(rs.getBytes(2)),uuid(rs.getBytes(3)),rs.getString(4),rs.getString(5),
                        rs.getBigDecimal(6),rs.getBigDecimal(7),rs.getBigDecimal(8),rs.getBigDecimal(9),uuid(rs.getBytes(10)))).list();
        String number=jdbc.sql("SELECT receipt_number FROM goods_receipts WHERE id=?").param(bytes(id)).query(String.class).single();
        return new GoodsReceiptResponse(receipt.id(),number,receipt.order(),receipt.warehouse(),"POSTED",receipt.actor(),receipt.receivedAt(),lines);
    }

    private void authorizeRead(Jwt principal,Order order) { authorizeWarehouseOrCost(principal,order.warehouse()); }
    private void authorizeWarehouseOrCost(Jwt principal,UUID warehouse) {
        if(!authorization.canReadWarehouse(principal,warehouse)&&!authorization.hasCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_READ))
            throw denied();
    }
    private boolean canReadCost(Jwt principal) { return authorization.hasCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_READ); }
    private UUID recentSuperAdmin(Jwt principal) {
        UUID actor=authorization.requireSuperAdminGlobal(principal);Long version=principal.getClaim("authorization_version");UUID session;
        try { session=UUID.fromString(principal.getClaimAsString("sid")); } catch(RuntimeException invalid) { throw denied(); }
        if(version==null||!sessions.isRecentlyAuthenticated(session,actor,version,REAUTH_WINDOW)) throw denied();return actor;
    }
    private static void requireVersion(Order order,long expected) { if(order.version()!=expected) throw conflict("Purchase order changed; reload and retry."); }
    private static void validateCreate(CreateCommand c,Clock clock) {
        if(c==null||c.supplierId()==null||c.warehouseId()==null||c.expectedDeliveryDate()==null||c.idempotencyKey()==null||c.lines()==null||c.lines().isEmpty()||c.lines().size()>50)
            throw new IllegalArgumentException("Supplier, warehouse, delivery date, idempotency key and 1 to 50 lines are required.");
        requiredReason(c.reason());if(c.expectedDeliveryDate().isBefore(LocalDate.now(clock))) throw new IllegalArgumentException("Expected delivery date cannot be in the past.");
    }
    private static void validateReceipt(ReceiptCommand c) {
        if(c==null||c.purchaseOrderId()==null||c.expectedOrderVersion()<0||c.idempotencyKey()==null||c.lines()==null||c.lines().isEmpty()||c.lines().size()>50)
            throw new IllegalArgumentException("Purchase order, expected version, idempotency key and 1 to 50 receipt lines are required.");requiredReason(c.reason());
    }
    private static void validateAction(VersionedAction a,String name) { if(a==null||a.expectedVersion()<0) throw new IllegalArgumentException(name+" expected version is required.");requiredReason(a.reason()); }
    private static void requiredReason(String value) { if(value==null||value.isBlank()||value.strip().length()>1000) throw new IllegalArgumentException("A reason up to 1000 characters is required."); }
    private static BigDecimal quantity(BigDecimal value,String field) { if(value==null||value.signum()<=0||value.compareTo(MAX)>0||value.scale()>6&&value.stripTrailingZeros().scale()>6) throw new IllegalArgumentException(field+" must be positive and fit DECIMAL(19,6).");return value; }
    private static BigDecimal nonnegative(BigDecimal value,String field) { if(value==null||value.signum()<0||value.compareTo(MAX)>0||value.scale()>6&&value.stripTrailingZeros().scale()>6) throw new IllegalArgumentException(field+" must be nonnegative and fit DECIMAL(19,6).");return value; }
    private static BigDecimal exactBase(BigDecimal value) { try { return value.setScale(6,java.math.RoundingMode.UNNECESSARY); } catch(ArithmeticException e) { throw new IllegalArgumentException("Converted quantity cannot be represented in six base-unit decimals.",e); } }
    private static void validatePage(int page,int size) { if(page<0||size<1||size>100) throw new IllegalArgumentException("Page must be nonnegative and size must be between 1 and 100."); }
    private static String fingerprint(ReceiptCommand c) {
        try {
            StringBuilder value=new StringBuilder(c.purchaseOrderId().toString()).append('|').append(c.reason().strip());
            c.lines().stream().sorted(Comparator.comparing(x->x.purchaseOrderLineId().toString())).forEach(x->value.append('|').append(x.purchaseOrderLineId())
                    .append(':').append(normal(x.deliveredQuantity())).append(':').append(normal(x.acceptedQuantity())).append(':').append(normal(x.damagedQuantity())).append(':').append(normal(x.rejectedQuantity())));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.toString().getBytes(StandardCharsets.UTF_8)));
        } catch(Exception impossible) { throw new IllegalStateException("Unable to fingerprint receipt command.",impossible); }
    }
    private static String normal(BigDecimal value) { return value==null?"null":value.stripTrailingZeros().toPlainString(); }
    private Map<String,Object> orderAuditValues(String number,String status,PurchaseOrderCalculations.Totals totals) { Map<String,Object> m=new LinkedHashMap<>();m.put("orderNumber",number);m.put("status",status);m.put("netTotal",totals.netAmount().toPlainString());m.put("taxTotal",totals.taxAmount().toPlainString());m.put("orderTotal",totals.totalAmount().toPlainString());return m; }
    private static Order orderRow(ResultSet rs,int n)throws SQLException { return new Order(uuid(rs.getBytes(1)),rs.getString(2),uuid(rs.getBytes(3)),rs.getString(4),uuid(rs.getBytes(5)),rs.getString(6),rs.getDate(7).toLocalDate(),rs.getString(8),rs.getBigDecimal(9),rs.getBigDecimal(10),rs.getBigDecimal(11),uuid(rs.getBytes(12)),uuid(rs.getBytes(13)),rs.getString(14),rs.getString(15),rs.getString(16),rs.getTimestamp(17).toInstant(),instant(rs.getTimestamp(18)),instant(rs.getTimestamp(19)),rs.getLong(20)); }
    private static PurchaseLine lineRow(ResultSet rs)throws SQLException { BigDecimal ordered=rs.getBigDecimal(10),fulfilled=rs.getBigDecimal(11);return new PurchaseLine(uuid(rs.getBytes(1)),uuid(rs.getBytes(2)),rs.getString(3),rs.getString(4),uuid(rs.getBytes(5)),uuid(rs.getBytes(6)),uuid(rs.getBytes(7)),rs.getString(8),rs.getBigDecimal(9),ordered,fulfilled,ordered.subtract(fulfilled),rs.getBigDecimal(12),rs.getString(13),rs.getBigDecimal(14),rs.getBigDecimal(15),rs.getBigDecimal(16),rs.getBigDecimal(17),rs.getBigDecimal(18),rs.getBigDecimal(19),rs.getLong(20),QuantityClassification.valueOf(rs.getString(21)),QuantityClassification.valueOf(rs.getString(22))); }
    private static Receipt receiptRow(ResultSet rs,int n)throws SQLException { return new Receipt(uuid(rs.getBytes(1)),uuid(rs.getBytes(2)),uuid(rs.getBytes(3)),uuid(rs.getBytes(4)),rs.getString(5),rs.getTimestamp(6).toInstant()); }
    private static Instant instant(Timestamp value) { return value==null?null:value.toInstant(); }
    private static byte[] bytes(UUID id) { return id==null?null:ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    private static UUID uuid(byte[] b) { if(b==null)return null;ByteBuffer x=ByteBuffer.wrap(b);return new UUID(x.getLong(),x.getLong()); }
    private static ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND,"Purchase order, line, supplier, warehouse or receipt was not found."); }
    private static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT,message); }
    private static AccessDeniedException denied() { return new AccessDeniedException("The requested procurement action is not authorized."); }

    public record CreateCommand(UUID supplierId,UUID warehouseId,LocalDate expectedDeliveryDate,UUID idempotencyKey,String reason,List<LineCommand> lines) { }
    public record LineCommand(UUID offerId,BigDecimal quantity,BigDecimal discountPercent) { }
    public record VersionedAction(long expectedVersion,String reason) { }
    public record Decision(String outcome,long expectedVersion,String reason) { }
    public record ReceiptCommand(UUID purchaseOrderId,long expectedOrderVersion,UUID idempotencyKey,String reason,List<ReceiptLineCommand> lines) { }
    public record ReceiptLineCommand(UUID purchaseOrderLineId,BigDecimal deliveredQuantity,BigDecimal acceptedQuantity,BigDecimal damagedQuantity,BigDecimal rejectedQuantity) { }
    public record PurchaseOrderPage(List<PurchaseOrderResponse> content,int page,int size,int totalElements,int totalPages) { }
    public record ReceiptPage(List<GoodsReceiptResponse> content,int page,int size,int totalElements,int totalPages) { }
    public record PurchaseOrderResponse(UUID id,String orderNumber,UUID supplierId,String supplierName,UUID warehouseId,String status,LocalDate expectedDeliveryDate,
            String currency,BigDecimal netTotal,BigDecimal taxTotal,BigDecimal orderTotal,UUID createdBy,UUID reviewerId,String reason,String decisionReason,String cancelReason,
            Instant createdAt,Instant submittedAt,Instant decidedAt,long version,List<PurchaseLineResponse> lines) { }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PurchaseLineResponse(UUID id,UUID productId,String sku,String productName,UUID mappingId,UUID supplierOfferId,UUID quotationId,String purchaseUnit,
            BigDecimal conversionFactor,BigDecimal orderedQuantity,BigDecimal fulfilledQuantity,BigDecimal outstandingQuantity,BigDecimal quotedUnitPrice,String priceBasis,
            BigDecimal discountPercent,BigDecimal gstRate,BigDecimal baseUnitCost,BigDecimal netAmount,BigDecimal taxAmount,BigDecimal lineTotal,long version) { }
    public record GoodsReceiptResponse(UUID id,String receiptNumber,UUID purchaseOrderId,UUID warehouseId,String status,UUID receivedBy,Instant receivedAt,List<GoodsReceiptLineResponse> lines) { }
    public record GoodsReceiptLineResponse(UUID id,UUID purchaseOrderLineId,UUID productId,String sku,String productName,BigDecimal deliveredQuantity,
            BigDecimal acceptedQuantity,BigDecimal damagedQuantity,BigDecimal rejectedQuantity,UUID stockMovementId) { }

    private record Supplier(String status) { }
    private record Warehouse(String status,boolean procurementAllowed,String safety,String suspension) { Warehouse(String status,boolean procurementAllowed){this(status,procurementAllowed,null,null);} }
    private record Mapping(UUID id,String status) { }
    private record Offer(UUID id,UUID supplierId,UUID productId,String unit,BigDecimal factor,BigDecimal minimum,BigDecimal increment,String status,
            UUID quotationId,BigDecimal price,String priceBasis,String quoteStatus,Instant expiresAt,String baseUnit,BigDecimal gstRate,String taxTreatment,
            String productStatus,QuantityClassification baseClassification,QuantityClassification purchaseClassification) { }
    private record LineDraft(UUID id,UUID product,UUID mapping,UUID offer,UUID quotation,String unit,BigDecimal factor,BigDecimal quantity,BigDecimal price,
            String priceBasis,BigDecimal discount,BigDecimal gstRate,PurchaseOrderCalculations.LineAmounts amounts) { }
    private record Order(UUID id,String number,UUID supplier,String supplierName,UUID warehouse,String status,LocalDate deliveryDate,String currency,
            BigDecimal netTotal,BigDecimal taxTotal,BigDecimal total,UUID creator,UUID reviewer,String reason,String decisionReason,String cancelReason,
            Instant createdAt,Instant submittedAt,Instant decidedAt,long version) { }
    private record PurchaseLine(UUID id,UUID product,String sku,String productName,UUID mapping,UUID offer,UUID quotation,String unit,BigDecimal factor,
            BigDecimal ordered,BigDecimal fulfilled,BigDecimal outstanding,BigDecimal price,String priceBasis,BigDecimal discount,BigDecimal gstRate,
            BigDecimal baseUnitCost,BigDecimal netAmount,BigDecimal taxAmount,BigDecimal total,long version,QuantityClassification classification,
            QuantityClassification purchaseClassification) { }
    private record Balance(BigDecimal physical,String valuationStatus,BigDecimal value,long version) { }
    private record Receipt(UUID id,UUID order,UUID warehouse,UUID actor,String fingerprint,Instant receivedAt) { }
}
