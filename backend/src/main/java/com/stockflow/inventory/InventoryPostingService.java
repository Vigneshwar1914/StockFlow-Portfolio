package com.stockflow.inventory;

import com.stockflow.catalogue.QuantityClassification;
import com.stockflow.catalogue.QuantityRules;
import com.stockflow.employee.AuthorizationService;
import com.stockflow.platform.audit.BusinessAuditService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Controlled posting boundary; Batch 3.2 enables only independently approved opening stock. */
@Service
public class InventoryPostingService {
    private final JdbcClient jdbc;
    private final AuthorizationService authorization;
    private final BusinessAuditService audit;
    private final InventoryPostingAvailability availability;
    private final Clock clock;

    public InventoryPostingService(JdbcClient jdbc, AuthorizationService authorization, BusinessAuditService audit,
                                   InventoryPostingAvailability availability, Clock clock) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.audit = audit;
        this.availability = availability;
        this.clock = clock;
    }

    @Transactional
    public PostingResponse post(Jwt principal, PostingCommand command) {
        return postInternal(principal, command, Workflow.NONE);
    }

    /** Only the sales dispatch workflow may use this guarded entry point for stock issues. */
    @Transactional
    public PostingResponse postSalesDispatch(Jwt principal, PostingCommand command) {
        if (command == null || command.movementType() != MovementType.ISSUE) {
            throw new IllegalArgumentException("Sales dispatch posting requires an ISSUE command.");
        }
        return postInternal(principal, command, Workflow.SALES_DISPATCH);
    }

    @Transactional
    public PostingResponse postTransferDispatch(Jwt principal, PostingCommand command) {
        requireMovement(command, MovementType.ISSUE);
        return postInternal(principal, command, Workflow.TRANSFER_DISPATCH);
    }

    @Transactional
    public PostingResponse postTransferReceipt(Jwt principal, PostingCommand command) {
        requireMovement(command, MovementType.RECEIPT);
        return postInternal(principal, command, Workflow.TRANSFER_RECEIPT);
    }

    @Transactional
    public PostingResponse postApprovedAdjustment(Jwt principal, PostingCommand command) {
        requireMovement(command, MovementType.ADJUSTMENT);
        return postInternal(principal, command, Workflow.APPROVED_ADJUSTMENT);
    }

    private PostingResponse postInternal(Jwt principal, PostingCommand command, Workflow workflow) {
        validateCommand(command);
        Actor actor = authorize(principal, command.warehouseId());
        if (!availability.enabled(command.movementType()) && !workflow.permits(command.movementType()))
            throw conflict("This inventory posting workflow is not enabled.");
        String sourceType=jdbc.sql("SELECT document_type FROM inventory_source_documents WHERE id=?")
                .param(bytes(command.sourceDocumentId())).query(String.class).optional().orElse("");
        if (command.movementType() == MovementType.OPENING_STOCK && !sourceType.equals("OPENING_STOCK"))
            throw conflict("Opening stock must originate from its approved request workflow.");
        if (command.movementType() == MovementType.RECEIPT && workflow == Workflow.NONE) {
            if (!sourceType.equals("GOODS_RECEIPT")) throw conflict("Receipt posting must originate from a goods receipt.");
            byte[] documentId=jdbc.sql("SELECT document_id FROM inventory_source_documents WHERE id=?")
                    .param(bytes(command.sourceDocumentId())).query(byte[].class).optional().orElse(null);
            if(documentId==null || !jdbc.sql("SELECT COUNT(*) FROM goods_receipts WHERE id=? AND status='POSTED'")
                    .param(documentId).query(Integer.class).single().equals(1))
                throw conflict("Receipt posting requires its persisted goods receipt.");
        }
        if (command.movementType() == MovementType.ISSUE && workflow == Workflow.NONE) {
            if (!sourceType.equals("SALES_DISPATCH")) throw conflict("Issue posting must originate from a sales dispatch.");
            byte[] documentId=jdbc.sql("SELECT document_id FROM inventory_source_documents WHERE id=?")
                    .param(bytes(command.sourceDocumentId())).query(byte[].class).optional().orElse(null);
            if(documentId==null || !jdbc.sql("SELECT COUNT(*) FROM sales_dispatches WHERE id=? AND status='POSTED'")
                    .param(documentId).query(Integer.class).single().equals(1))
                throw conflict("Issue posting requires its persisted sales dispatch.");
        }
        if (workflow == Workflow.TRANSFER_DISPATCH) validateTransferDispatch(command, sourceType);
        if (workflow == Workflow.TRANSFER_RECEIPT) validateTransferReceipt(command, sourceType);
        if (workflow == Workflow.APPROVED_ADJUSTMENT) validateApprovedAdjustment(command, sourceType);

        byte[] mappingId = bytes(command.mappingId());
        byte[] warehouseId = bytes(command.warehouseId());
        byte[] productBytes = jdbc.sql("SELECT product_id FROM product_warehouse_mappings WHERE id=? AND warehouse_id=?")
                .params(mappingId, warehouseId).query(byte[].class).optional().orElseThrow(InventoryPostingService::notFound);
        UUID productId = uuid(productBytes);
        if (command.movementType() == MovementType.ISSUE && workflow == Workflow.SALES_DISPATCH) {
            byte[] dispatchId=jdbc.sql("SELECT d.document_id FROM inventory_source_documents d JOIN sales_dispatches s ON s.id=d.document_id WHERE d.id=? AND s.warehouse_id=? AND s.status='POSTED'")
                    .params(bytes(command.sourceDocumentId()),warehouseId).query(byte[].class).optional().orElse(null);
            if(dispatchId==null || !jdbc.sql("SELECT COUNT(*) FROM sales_dispatch_lines dl JOIN sales_order_lines ol ON ol.id=dl.sales_order_line_id WHERE dl.dispatch_id=? AND ol.mapping_id=? AND dl.dispatched_quantity>0")
                    .params(dispatchId,mappingId).query(Integer.class).single().equals(1))
                throw conflict("Issue posting must match a persisted dispatch line for this warehouse mapping.");
        }
        ProductUnit product = lockCatalogueAndProduct(productId);
        String warehouseStatus = lockWarehouse(command.warehouseId());
        actor = authorize(principal, command.warehouseId());
        if (!"ACTIVE".equals(product.status()) || !"ACTIVE".equals(warehouseStatus)) {
            throw conflict("Stock posting requires an active product and active warehouse.");
        }
        Mapping mapping = jdbc.sql("SELECT lifecycle_status FROM product_warehouse_mappings WHERE id=? AND warehouse_id=? FOR UPDATE")
                .params(mappingId, warehouseId).query((rs, row) -> new Mapping(rs.getString(1)))
                .optional().orElseThrow(InventoryPostingService::notFound);
        if (!"ENABLED".equals(mapping.status())) throw conflict("Stock posting requires an enabled product-warehouse mapping.");

        Balance before = jdbc.sql("""
                        SELECT id,sellable_quantity,damaged_quantity,quarantined_quantity,physical_quantity,
                               valuation_status,carrying_value,next_posting_sequence,version
                        FROM inventory_balances WHERE mapping_id=? FOR UPDATE
                        """).param(mappingId).query(InventoryPostingService::balance).optional()
                .orElseThrow(() -> conflict("Enabled mapping has no authoritative inventory balance."));
        Movement existing = jdbc.sql("""
                        SELECT id,mapping_id,sequence_number,idempotency_key,movement_type,source_document_id,
                               actor_employee_id,authorization_context,occurred_at,correlation_id,reversal_of_movement_id,
                               sellable_before,sellable_delta,sellable_after,damaged_before,damaged_delta,damaged_after,
                               quarantined_before,quarantined_delta,quarantined_after,valuation_status,
                               carrying_value_delta,reason
                        FROM stock_movements WHERE mapping_id=? AND idempotency_key=?
                        """).params(mappingId, bytes(command.idempotencyKey())).query(InventoryPostingService::movement)
                .optional().orElse(null);
        if (existing != null) {
            if (!matches(existing, command, actor)) throw conflict("Idempotency key was already used for a different posting command or actor.");
            return response(existing);
        }
        if (before.version() != command.expectedBalanceVersion()) throw conflict("Inventory balance changed; reload and retry the posting.");

        BigDecimal sellableDelta = InventoryQuantities.delta(command.sellableDelta(), product.classification());
        BigDecimal damagedDelta = InventoryQuantities.delta(command.damagedDelta(), product.classification());
        BigDecimal quarantinedDelta = InventoryQuantities.delta(command.quarantinedDelta(), product.classification());
        validateMovementDirection(command.movementType(), sellableDelta, damagedDelta, quarantinedDelta, command.reversalOfMovementId());
        if (command.movementType() == MovementType.OPENING_STOCK
                && (sellableDelta.signum()<=0||damagedDelta.signum()!=0||quarantinedDelta.signum()!=0||command.carryingValueDelta()==null)) {
            throw new IllegalArgumentException("Opening stock must add valued sellable quantity only.");
        }
        if (command.reversalOfMovementId() != null) validateReversal(command, sellableDelta, damagedDelta, quarantinedDelta);
        BigDecimal sellableAfter = InventoryQuantities.after(before.sellable(), sellableDelta);
        BigDecimal damagedAfter = InventoryQuantities.after(before.damaged(), damagedDelta);
        BigDecimal quarantinedAfter = InventoryQuantities.after(before.quarantined(), quarantinedDelta);
        BigDecimal physicalBefore = InventoryQuantities.physical(before.sellable(), before.damaged(), before.quarantined());
        BigDecimal physicalAfter = InventoryQuantities.physical(sellableAfter, damagedAfter, quarantinedAfter);
        if (command.movementType() == MovementType.OPENING_STOCK
                && (physicalBefore.signum() != 0 || before.valuationStatus().equals("VALUED"))) {
            throw conflict("Opening stock is allowed only once on a zero, unvalued balance.");
        }
        BigDecimal carryingValue = afterValue(before, command.carryingValueDelta(), physicalBefore, physicalAfter);
        String valuationStatus = command.carryingValueDelta() == null ? before.valuationStatus() : "VALUED";
        long sequence = before.nextSequence();
        UUID movementId = UUID.randomUUID();
        Timestamp occurredAt = Timestamp.from(clock.instant());
        insertMovement(movementId, sequence, command, actor, occurredAt, sellableDelta, damagedDelta, quarantinedDelta,
                before, sellableAfter, damagedAfter, quarantinedAfter);
        int updated = jdbc.sql("""
                        UPDATE inventory_balances
                        SET sellable_quantity=?,damaged_quantity=?,quarantined_quantity=?,valuation_status=?,carrying_value=?,
                            next_posting_sequence=?,version=version+1,updated_at=CURRENT_TIMESTAMP(6)
                        WHERE id=? AND version=?
                        """).params(sellableAfter, damagedAfter, quarantinedAfter, valuationStatus, carryingValue,
                Math.addExact(sequence, 1), bytes(before.id()), before.version()).update();
        if (updated != 1) throw conflict("Inventory balance changed during posting; retry in a fresh transaction.");

        Balance after = jdbc.sql("""
                        SELECT id,sellable_quantity,damaged_quantity,quarantined_quantity,physical_quantity,
                               valuation_status,carrying_value,next_posting_sequence,version
                        FROM inventory_balances WHERE id=?
                        """).param(bytes(before.id())).query(InventoryPostingService::balance).single();
        audit.recordInventoryMovement(actor.employeeId(), actor.context(), movementId,
                balanceValues(before), balanceValues(after), command.reason(), command.correlationId());
        return new PostingResponse(movementId, command.mappingId(), sequence, command.idempotencyKey(),
                before.sellable(), sellableDelta, sellableAfter, before.damaged(), damagedDelta, damagedAfter,
                before.quarantined(), quarantinedDelta, quarantinedAfter, physicalBefore, physicalAfter,
                valuationStatus, command.carryingValueDelta(), occurredAt.toInstant());
    }

    private void validateTransferDispatch(PostingCommand command,String sourceType) {
        if(!"WAREHOUSE_TRANSFER_DISPATCH".equals(sourceType)) throw conflict("Transfer issue requires its persisted dispatch.");
        Integer valid=jdbc.sql("""
                SELECT COUNT(*) FROM inventory_source_documents src
                JOIN warehouse_transfer_dispatches d ON d.id=src.document_id
                JOIN warehouse_transfer_dispatch_lines dl ON dl.dispatch_id=d.id
                JOIN warehouse_transfer_lines tl ON tl.id=dl.transfer_line_id
                WHERE src.id=? AND tl.source_mapping_id=? AND dl.quantity=? AND dl.stock_movement_id IS NULL
                """).params(bytes(command.sourceDocumentId()),bytes(command.mappingId()),command.sellableDelta().negate()).query(Integer.class).single();
        if(valid!=1) throw conflict("Transfer issue must exactly match an unposted persisted dispatch line.");
    }

    private void validateTransferReceipt(PostingCommand command,String sourceType) {
        if(!"WAREHOUSE_TRANSFER_RECEIPT".equals(sourceType)) throw conflict("Transfer receipt requires its persisted receipt.");
        Integer valid=jdbc.sql("""
                SELECT COUNT(*) FROM inventory_source_documents src
                JOIN warehouse_transfer_receipts r ON r.id=src.document_id
                JOIN warehouse_transfer_receipt_lines rl ON rl.receipt_id=r.id
                JOIN warehouse_transfer_lines tl ON tl.id=rl.transfer_line_id
                WHERE src.id=? AND tl.destination_mapping_id=? AND rl.quantity=? AND rl.stock_movement_id IS NULL
                """).params(bytes(command.sourceDocumentId()),bytes(command.mappingId()),command.sellableDelta()).query(Integer.class).single();
        if(valid!=1) throw conflict("Transfer receipt must exactly match an unposted persisted receipt line.");
    }

    private void validateApprovedAdjustment(PostingCommand command,String sourceType) {
        if(!"STOCK_ADJUSTMENT".equals(sourceType)) throw conflict("Adjustment posting requires an approved adjustment request.");
        Integer valid=jdbc.sql("""
                SELECT COUNT(*) FROM stock_adjustments a JOIN inventory_source_documents src ON src.document_id=a.id
                WHERE src.id=? AND a.mapping_id=? AND a.status='APPROVED' AND a.stock_movement_id IS NULL
                  AND a.sellable_delta=? AND a.damaged_delta=? AND a.quarantined_delta=?
                """).params(bytes(command.sourceDocumentId()),bytes(command.mappingId()),command.sellableDelta(),
                command.damagedDelta(),command.quarantinedDelta()).query(Integer.class).single();
        if(valid!=1) throw conflict("Adjustment posting must exactly match its approved request.");
    }

    private static void requireMovement(PostingCommand command,MovementType expected) {
        if(command==null||command.movementType()!=expected) throw new IllegalArgumentException("The guarded workflow requires a "+expected+" movement.");
    }

    private Actor authorize(Jwt principal, UUID warehouseId) {
        if (authorization.hasSuperAdminGlobal(principal)) {
            UUID actor = authorization.requireSuperAdminGlobal(principal);
            return new Actor(actor, "SUPER_ADMIN:GLOBAL");
        }
        UUID actor = authorization.requireWarehouseInventoryManagerWrite(principal, warehouseId);
        return new Actor(actor, "WAREHOUSE:INVENTORY_MANAGER");
    }

    private ProductUnit lockCatalogueAndProduct(UUID productId) {
        jdbc.sql("SELECT guard_id FROM category_hierarchy_guard WHERE guard_id=1 FOR UPDATE").query(Integer.class).single();
        jdbc.sql("SELECT id FROM categories ORDER BY id FOR UPDATE").query(byte[].class).list();
        return jdbc.sql("SELECT lifecycle_status,base_unit_code FROM products WHERE id=? FOR UPDATE").param(bytes(productId))
                .query((rs, row) -> new ProductUnit(rs.getString(1), classification(rs.getString(2))))
                .optional().orElseThrow(InventoryPostingService::notFound);
    }

    private String lockWarehouse(UUID warehouseId) {
        jdbc.sql("SELECT lock_version FROM warehouse_organization_lock WHERE lock_key='LIFECYCLE' FOR UPDATE")
                .query(Long.class).single();
        return jdbc.sql("SELECT lifecycle_status,safety_restriction FROM warehouses WHERE id=? FOR UPDATE")
                .param(bytes(warehouseId)).query((rs, row) -> {
                    if (rs.getString(2) != null) throw conflict("A safety-restricted warehouse cannot post physical stock.");
                    return rs.getString(1);
                }).optional().orElseThrow(InventoryPostingService::notFound);
    }

    private QuantityClassification classification(String unitCode) {
        if (unitCode == null) throw conflict("Product must have a base unit before stock can be posted.");
        return jdbc.sql("SELECT quantity_classification FROM units_of_measure WHERE unit_code=?").param(unitCode)
                .query((rs, row) -> QuantityClassification.valueOf(rs.getString(1))).optional()
                .orElseThrow(() -> conflict("Product base unit is unavailable."));
    }

    private void validateReversal(PostingCommand command, BigDecimal sellable, BigDecimal damaged, BigDecimal quarantined) {
        Movement original = jdbc.sql("""
                        SELECT id,mapping_id,sequence_number,idempotency_key,movement_type,source_document_id,
                        actor_employee_id,authorization_context,occurred_at,correlation_id,reversal_of_movement_id,
                        sellable_before,sellable_delta,sellable_after,damaged_before,damaged_delta,damaged_after,
                        quarantined_before,quarantined_delta,quarantined_after,valuation_status,carrying_value_delta,reason
                        FROM stock_movements WHERE id=? AND mapping_id=? FOR UPDATE
                        """)
                .params(bytes(command.reversalOfMovementId()), bytes(command.mappingId()))
                .query(InventoryPostingService::movement).optional()
                .orElseThrow(() -> conflict("The referenced movement cannot be reversed for this mapping."));
        if (original.reversalOf() != null || sellable.compareTo(original.sellableDelta().negate()) != 0
                || damaged.compareTo(original.damagedDelta().negate()) != 0
                || quarantined.compareTo(original.quarantinedDelta().negate()) != 0
                || !sameDecimal(command.carryingValueDelta(), original.carryingValueDelta() == null
                        ? null : original.carryingValueDelta().negate())) {
            throw conflict("A reversal must reference an unreversed movement and exactly negate its stock and valuation deltas.");
        }
        if (jdbc.sql("SELECT EXISTS(SELECT 1 FROM stock_movements WHERE reversal_of_movement_id=?)")
                .param(bytes(original.id())).query(Boolean.class).single()) {
            throw conflict("The referenced movement has already been reversed.");
        }
    }

    private static void validateMovementDirection(MovementType type, BigDecimal sellableDelta, BigDecimal damagedDelta,
                                                  BigDecimal quarantinedDelta, UUID reversal) {
        BigDecimal physicalDelta = sellableDelta.add(damagedDelta).add(quarantinedDelta);
        if (type == MovementType.REVERSAL && reversal == null) throw new IllegalArgumentException("A reversal must reference its original movement.");
        if (type != MovementType.REVERSAL && reversal != null) throw new IllegalArgumentException("Only a reversal may reference an original movement.");
        if ((type == MovementType.RECEIPT || type == MovementType.OPENING_STOCK) && physicalDelta.signum() <= 0) throw new IllegalArgumentException("A receipt must increase physical stock.");
        if (type == MovementType.ISSUE && physicalDelta.signum() >= 0) throw new IllegalArgumentException("An issue must decrease physical stock.");
        if (type == MovementType.BUCKET_TRANSFER && physicalDelta.signum() != 0) throw new IllegalArgumentException("A bucket transfer must preserve physical stock.");
        boolean noBucketChange = sellableDelta.signum() == 0 && damagedDelta.signum() == 0 && quarantinedDelta.signum() == 0;
        if (noBucketChange) throw new IllegalArgumentException("A movement must change at least one stock bucket.");
        if (physicalDelta.signum() == 0 && type != MovementType.BUCKET_TRANSFER && type != MovementType.REVERSAL
                && type != MovementType.ADJUSTMENT) {
            throw new IllegalArgumentException("Only a bucket transfer or its reversal may preserve physical quantity.");
        }
    }

    private static BigDecimal afterValue(Balance before, BigDecimal delta, BigDecimal physicalBefore, BigDecimal physicalAfter) {
        if (delta == null) {
            if (before.valuationStatus().equals("VALUED")) {
                throw conflict("A valued balance requires a valuation delta for every stock movement.");
            }
            return before.carryingValue();
        }
        validateMoney(delta, "Carrying value delta");
        BigDecimal valueBefore = before.carryingValue();
        if (valueBefore == null) {
            if (physicalBefore.signum() != 0) throw conflict("Cannot value stock with unknown prior carrying value; valuation integration is required.");
            valueBefore = BigDecimal.ZERO.setScale(6);
        }
        BigDecimal result = valueBefore.add(delta);
        validateMoney(result, "Carrying value");
        if (result.signum() < 0 || physicalAfter.signum() == 0 && result.signum() != 0) {
            throw new IllegalArgumentException("Carrying value must remain nonnegative and be zero when physical stock is zero.");
        }
        return result.setScale(6);
    }

    private static void validateMoney(BigDecimal amount, String name) {
        if (amount.abs().compareTo(InventoryQuantities.MAX) > 0 || amount.scale() > 6 && amount.stripTrailingZeros().scale() > 6) {
            throw new IllegalArgumentException(name + " must fit DECIMAL(19,6) without rounding.");
        }
    }

    private void insertMovement(UUID id, long sequence, PostingCommand command, Actor actor, Timestamp occurredAt,
                                BigDecimal sellableDelta, BigDecimal damagedDelta, BigDecimal quarantinedDelta,
                                Balance before, BigDecimal sellableAfter, BigDecimal damagedAfter, BigDecimal quarantinedAfter) {
        jdbc.sql("""
                INSERT INTO stock_movements(id,mapping_id,sequence_number,idempotency_key,movement_type,source_document_id,
                    actor_employee_id,authorization_context,occurred_at,correlation_id,reversal_of_movement_id,
                    sellable_before,sellable_delta,sellable_after,damaged_before,damaged_delta,damaged_after,
                    quarantined_before,quarantined_delta,quarantined_after,valuation_status,carrying_value_delta,reason)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """).params(bytes(id), bytes(command.mappingId()), sequence, bytes(command.idempotencyKey()), command.movementType().name(),
                bytes(command.sourceDocumentId()), bytes(actor.employeeId()), actor.context(), occurredAt,
                bytes(command.correlationId()), bytes(command.reversalOfMovementId()), before.sellable(), sellableDelta, sellableAfter,
                before.damaged(), damagedDelta, damagedAfter, before.quarantined(), quarantinedDelta, quarantinedAfter,
                command.carryingValueDelta() == null ? "UNVALUED" : "VALUED", command.carryingValueDelta(), command.reason()).update();
    }

    private boolean matches(Movement movement, PostingCommand command, Actor actor) {
        return movement.mappingId().equals(command.mappingId()) && movement.type().equals(command.movementType().name())
                && movement.actor().equals(actor.employeeId()) && movement.authorizationContext().equals(actor.context())
                && movement.sourceDocumentId().equals(command.sourceDocumentId())
                && movement.correlationId().equals(command.correlationId())
                && Objects.equals(movement.reversalOf(), command.reversalOfMovementId())
                && Objects.equals(movement.reason(), command.reason())
                && movement.sellableDelta().compareTo(command.sellableDelta()) == 0
                && movement.damagedDelta().compareTo(command.damagedDelta()) == 0
                && movement.quarantinedDelta().compareTo(command.quarantinedDelta()) == 0
                && sameDecimal(movement.carryingValueDelta(), command.carryingValueDelta());
    }

    private static boolean sameDecimal(BigDecimal left, BigDecimal right) {
        return left == null ? right == null : right != null && left.compareTo(right) == 0;
    }

    private static PostingResponse response(Movement movement) {
        BigDecimal physicalBefore = movement.sellableBefore().add(movement.damagedBefore()).add(movement.quarantinedBefore());
        BigDecimal physicalAfter = movement.sellableAfter().add(movement.damagedAfter()).add(movement.quarantinedAfter());
        return new PostingResponse(movement.id(), movement.mappingId(), movement.sequence(), movement.idempotencyKey(),
                movement.sellableBefore(), movement.sellableDelta(), movement.sellableAfter(), movement.damagedBefore(),
                movement.damagedDelta(), movement.damagedAfter(), movement.quarantinedBefore(), movement.quarantinedDelta(),
                movement.quarantinedAfter(), physicalBefore, physicalAfter, movement.valuationStatus(),
                movement.carryingValueDelta(), movement.occurredAt());
    }

    private static Map<String, Object> balanceValues(Balance value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sellable", value.sellable().toPlainString());
        result.put("damaged", value.damaged().toPlainString());
        result.put("quarantined", value.quarantined().toPlainString());
        result.put("physical", value.physical().toPlainString());
        result.put("valuationStatus", value.valuationStatus());
        result.put("carryingValue", value.carryingValue() == null ? null : value.carryingValue().toPlainString());
        return result;
    }

    private static Balance balance(ResultSet rs, int row) throws SQLException {
        return new Balance(uuid(rs.getBytes("id")), rs.getBigDecimal("sellable_quantity"), rs.getBigDecimal("damaged_quantity"),
                rs.getBigDecimal("quarantined_quantity"), rs.getBigDecimal("physical_quantity"), rs.getString("valuation_status"),
                rs.getBigDecimal("carrying_value"), rs.getLong("next_posting_sequence"), rs.getLong("version"));
    }

    private static Movement movement(ResultSet rs, int row) throws SQLException {
        Timestamp occurred = rs.getTimestamp("occurred_at");
        return new Movement(uuid(rs.getBytes("id")), uuid(rs.getBytes("mapping_id")), rs.getLong("sequence_number"),
                uuid(rs.getBytes("idempotency_key")), rs.getString("movement_type"), uuid(rs.getBytes("source_document_id")),
                uuid(rs.getBytes("actor_employee_id")), rs.getString("authorization_context"), occurred.toInstant(),
                uuid(rs.getBytes("correlation_id")), uuid(rs.getBytes("reversal_of_movement_id")),
                rs.getBigDecimal("sellable_before"), rs.getBigDecimal("sellable_delta"), rs.getBigDecimal("sellable_after"),
                rs.getBigDecimal("damaged_before"), rs.getBigDecimal("damaged_delta"), rs.getBigDecimal("damaged_after"),
                rs.getBigDecimal("quarantined_before"), rs.getBigDecimal("quarantined_delta"), rs.getBigDecimal("quarantined_after"),
                rs.getString("valuation_status"), rs.getBigDecimal("carrying_value_delta"), rs.getString("reason"));
    }

    private static void validateCommand(PostingCommand command) {
        if (command == null || command.mappingId() == null || command.warehouseId() == null || command.idempotencyKey() == null
                || command.sourceDocumentId() == null || command.movementType() == null || command.correlationId() == null
                || command.sellableDelta() == null || command.damagedDelta() == null || command.quarantinedDelta() == null
                || command.expectedBalanceVersion() < 0 || command.reason() == null || command.reason().isBlank()
                || command.reason().strip().length() > 1000) {
            throw new IllegalArgumentException("A complete posting command with a reason is required.");
        }
    }

    private static byte[] bytes(UUID value) { return value == null ? null : ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array(); }
    private static UUID uuid(byte[] value) { if (value == null) return null; ByteBuffer buffer = ByteBuffer.wrap(value); return new UUID(buffer.getLong(), buffer.getLong()); }
    private static ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "Enabled product-warehouse mapping was not found."); }
    private static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT, message); }

    public enum MovementType { OPENING_STOCK, RECEIPT, ISSUE, BUCKET_TRANSFER, ADJUSTMENT, REVERSAL }
    public record PostingCommand(UUID mappingId, UUID warehouseId, UUID idempotencyKey, UUID sourceDocumentId,
                                 MovementType movementType, long expectedBalanceVersion, BigDecimal sellableDelta,
                                 BigDecimal damagedDelta, BigDecimal quarantinedDelta, BigDecimal carryingValueDelta,
                                 UUID correlationId, UUID reversalOfMovementId, String reason) { }
    public record PostingResponse(UUID id, UUID mappingId, long sequenceNumber, UUID idempotencyKey,
                                  BigDecimal sellableBefore, BigDecimal sellableDelta, BigDecimal sellableAfter,
                                  BigDecimal damagedBefore, BigDecimal damagedDelta, BigDecimal damagedAfter,
                                  BigDecimal quarantinedBefore, BigDecimal quarantinedDelta, BigDecimal quarantinedAfter,
                                  BigDecimal physicalBefore, BigDecimal physicalAfter, String valuationStatus,
                                  BigDecimal carryingValueDelta, java.time.Instant occurredAt) { }

    private record Actor(UUID employeeId, String context) { }
    private enum Workflow {
        NONE, SALES_DISPATCH, TRANSFER_DISPATCH, TRANSFER_RECEIPT, APPROVED_ADJUSTMENT;
        boolean permits(MovementType type) {
            return this==SALES_DISPATCH&&type==MovementType.ISSUE
                    ||this==TRANSFER_DISPATCH&&type==MovementType.ISSUE
                    ||this==TRANSFER_RECEIPT&&type==MovementType.RECEIPT
                    ||this==APPROVED_ADJUSTMENT&&type==MovementType.ADJUSTMENT;
        }
    }
    private record ProductUnit(String status, QuantityClassification classification) { }
    private record Mapping(String status) { }
    private record Balance(UUID id, BigDecimal sellable, BigDecimal damaged, BigDecimal quarantined, BigDecimal physical,
                           String valuationStatus, BigDecimal carryingValue, long nextSequence, long version) { }
    private record Movement(UUID id, UUID mappingId, long sequence, UUID idempotencyKey, String type,
                            UUID sourceDocumentId, UUID actor, String authorizationContext, java.time.Instant occurredAt,
                            UUID correlationId, UUID reversalOf, BigDecimal sellableBefore, BigDecimal sellableDelta,
                            BigDecimal sellableAfter, BigDecimal damagedBefore, BigDecimal damagedDelta, BigDecimal damagedAfter,
                            BigDecimal quarantinedBefore, BigDecimal quarantinedDelta, BigDecimal quarantinedAfter,
                            String valuationStatus, BigDecimal carryingValueDelta, String reason) { }
}
