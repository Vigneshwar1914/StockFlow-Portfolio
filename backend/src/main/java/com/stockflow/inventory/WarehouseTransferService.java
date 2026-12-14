package com.stockflow.inventory;

import com.stockflow.auth.AuthenticationSessionService;
import com.stockflow.catalogue.QuantityClassification;
import com.stockflow.catalogue.QuantityRules;
import com.stockflow.employee.AuthorizationService;
import com.stockflow.platform.audit.BusinessAuditService;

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
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.*;

/**
 * Warehouse-scoped maker-checker transfer workflow; dispatch and receipt reuse the stock ledger.
 */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class WarehouseTransferService {
    private static final Duration REAUTH_WINDOW = Duration.ofMinutes(5);
    private final JdbcClient jdbc;
    private final AuthorizationService auth;
    private final AuthenticationSessionService sessions;
    private final InventoryPostingService posting;
    private final BusinessAuditService audit;
    private final Clock clock;

    public WarehouseTransferService(
            JdbcClient jdbc,
            AuthorizationService auth,
            AuthenticationSessionService sessions,
            InventoryPostingService posting,
            BusinessAuditService audit,
            Clock clock) {
        this.jdbc = jdbc;
        this.auth = auth;
        this.sessions = sessions;
        this.posting = posting;
        this.audit = audit;
        this.clock = clock;
    }

    public Transfer create(Jwt principal, Create command) {
        validateCreate(command);
        UUID actor =
                auth.requireWarehouseInventoryManagerWrite(principal, command.sourceWarehouseId());
        auth.requireWarehouseInventoryManagerWrite(principal, command.destinationWarehouseId());
        if (command.sourceWarehouseId().equals(command.destinationWarehouseId()))
            throw bad("Source and destination warehouses must differ.");
        var prior =
                jdbc.sql(
                                """
                                SELECT id, created_by, source_warehouse_id, destination_warehouse_id,
                                    reason
                                FROM warehouse_transfers
                                WHERE idempotency_key=?\
                                """)
                        .param(b(command.idempotencyKey()))
                        .query(
                                (r, n) ->
                                        new PriorTransfer(
                                                u(r.getBytes(1)),
                                                u(r.getBytes(2)),
                                                u(r.getBytes(3)),
                                                u(r.getBytes(4)),
                                                r.getString(5)))
                        .optional()
                        .orElse(null);
        if (prior != null) {
            if (!prior.maker.equals(actor)
                    || !prior.source.equals(command.sourceWarehouseId())
                    || !prior.destination.equals(command.destinationWarehouseId())
                    || !prior.reason.equals(clean(command.reason()))
                    || !sameTransferLines(prior.id, command.lines()))
                throw conflict("Idempotency key was used for another transfer request.");
            return get(principal, prior.id);
        }
        UUID id = UUID.randomUUID(), correlationId = UUID.randomUUID();
        Timestamp now = Timestamp.from(clock.instant());
        jdbc.sql(
                        """
                        INSERT INTO warehouse_transfers(id, transfer_number, idempotency_key, source_warehouse_id,
                            destination_warehouse_id, status, created_by, reason, correlation_id, created_at) VALUES(?, ?,
                            ?, ?, ?,'DRAFT', ?, ?, ?, ?)\
                        """)
                .params(
                        b(id),
                        "TR-" + id.toString().substring(0, 8).toUpperCase(Locale.ROOT),
                        b(command.idempotencyKey()),
                        b(command.sourceWarehouseId()),
                        b(command.destinationWarehouseId()),
                        b(actor),
                        clean(command.reason()),
                        b(correlationId),
                        now)
                .update();
        Set<UUID> products = new HashSet<>();
        for (TransferLineRequest line : command.lines()) {
            if (line == null
                    || line.productId() == null
                    || line.quantity() == null
                    || !products.add(line.productId()))
                throw bad(
                        "Each product and positive quantity must appear only once in a transfer.");
            QuantityClassification classification =
                    jdbc.sql(
                                    """
                                    SELECT u.quantity_classification
                                    FROM products p
                                    JOIN units_of_measure u ON u.unit_code=p.base_unit_code
                                    WHERE p.id=?\
                                    """)
                            .param(b(line.productId()))
                            .query((r, n) -> QuantityClassification.valueOf(r.getString(1)))
                            .optional()
                            .orElseThrow(() -> notFound("Product or base unit was not found."));
            QuantityRules.requireValid(line.quantity(), classification);
            MappingPair pair =
                    jdbc.sql(
                                    """
                                    SELECT s.id source_mapping, d.id destination_mapping
                                    FROM product_warehouse_mappings s
                                    JOIN product_warehouse_mappings d ON d.product_id=s.product_id
                                    WHERE s.product_id=?
                                    AND s.warehouse_id=?
                                    AND d.warehouse_id=?
                                    AND s.lifecycle_status='ENABLED'
                                    AND d.lifecycle_status='ENABLED'\
                                    """)
                            .params(
                                    b(line.productId()),
                                    b(command.sourceWarehouseId()),
                                    b(command.destinationWarehouseId()))
                            .query((r, n) -> new MappingPair(u(r.getBytes(1)), u(r.getBytes(2))))
                            .optional()
                            .orElseThrow(
                                    () ->
                                            notFound(
                                                    "Enabled product mapping was not found in both"
                                                            + " warehouses."));
            jdbc.sql(
                            """
                            INSERT INTO warehouse_transfer_lines(id, transfer_id, product_id, source_mapping_id,
                                destination_mapping_id, requested_quantity) VALUES(?, ?, ?, ?, ?, ?)\
                            """)
                    .params(
                            b(UUID.randomUUID()),
                            b(id),
                            b(line.productId()),
                            b(pair.source()),
                            b(pair.destination()),
                            line.quantity())
                    .update();
        }
        audit.recordWarehouseTransferChange(
                actor,
                "WAREHOUSE:INVENTORY_MANAGER",
                id,
                "TRANSFER_CREATED",
                null,
                Map.of("status", "DRAFT"),
                clean(command.reason()),
                correlationId);
        return get(principal, id);
    }

    public Transfer submit(Jwt principal, UUID id, VersionReason command) {
        validateVersion(command);
        Header header = lockTransfer(id);
        UUID actor = auth.requireWarehouseInventoryManagerWrite(principal, header.source);
        if (!header.status.equals("DRAFT") || header.version != command.expectedVersion())
            throw conflict("Transfer is stale or not a draft.");
        List<Line> lines = lines(id);
        if (lines.isEmpty()) throw bad("A transfer needs at least one product.");
        // Lock both warehouses in the same order even for transfers in opposite directions.
        UUID firstWarehouse =
                header.source.compareTo(header.destination) < 0
                        ? header.source
                        : header.destination;
        UUID secondWarehouse =
                firstWarehouse.equals(header.source) ? header.destination : header.source;
        lockWarehouse(firstWarehouse);
        lockWarehouse(secondWarehouse);
        for (Line line : lines) {
            Stock s = stock(line.source);
            if (!s.valuation.equals("VALUED") || s.value == null)
                throw conflict("Transfers require established inventory valuation.");
            BigDecimal reserved = reserved(line.source);
            if (s.sellable.subtract(reserved).compareTo(line.requested) < 0)
                throw conflict("Insufficient unreserved sellable stock.");
            jdbc.sql(
                            """
                            INSERT INTO warehouse_transfer_reservations(id, transfer_id, transfer_line_id, mapping_id,
                                reserved_quantity, created_at) VALUES(?, ?, ?, ?, ?, ?)\
                            """)
                    .params(
                            b(UUID.randomUUID()),
                            b(id),
                            b(line.id),
                            b(line.source),
                            line.requested,
                            Timestamp.from(clock.instant()))
                    .update();
        }
        jdbc.sql(
                        """
                        UPDATE warehouse_transfers
                        SET status='PENDING_APPROVAL', submitted_at=?, version=version+1
                        WHERE id=?
                        AND version=?\
                        """)
                .params(Timestamp.from(clock.instant()), b(id), header.version)
                .update();
        event(
                actor,
                "WAREHOUSE:INVENTORY_MANAGER",
                header,
                "TRANSFER_SUBMITTED",
                Map.of("status", header.status),
                Map.of("status", "PENDING_APPROVAL"),
                clean(command.reason()));
        return get(principal, id);
    }

    public Transfer decide(Jwt principal, UUID id, Decision command) {
        validateDecision(command);
        UUID reviewer = recentAdmin(principal);
        Header header = lockTransfer(id);
        if (!header.status.equals("PENDING_APPROVAL")
                || header.version != command.expectedVersion())
            throw conflict("Transfer is stale or no longer pending approval.");
        if (reviewer.equals(header.maker))
            throw new AccessDeniedException("The requester cannot approve their own transfer.");
        String outcome = command.outcome().toUpperCase(Locale.ROOT);
        if (!Set.of("APPROVED", "REJECTED").contains(outcome))
            throw bad("Decision must be APPROVED or REJECTED.");
        jdbc.sql(
                        """
                        UPDATE warehouse_transfers
                        SET status=?, reviewer_employee_id=?, decision_reason=?, decided_at=?,
                            version=version+1
                        WHERE id=?
                        AND version=?\
                        """)
                .params(
                        outcome,
                        b(reviewer),
                        clean(command.reason()),
                        Timestamp.from(clock.instant()),
                        b(id),
                        header.version)
                .update();
        if (outcome.equals("REJECTED")) release(id);
        event(
                reviewer,
                "SUPER_ADMIN:GLOBAL",
                header,
                "TRANSFER_" + outcome,
                Map.of("status", header.status),
                Map.of("status", outcome),
                clean(command.reason()));
        return get(principal, id);
    }

    public Transfer dispatch(Jwt principal, UUID id, Post command) {
        validatePost(command);
        Header header = lockTransfer(id);
        UUID actor = auth.requireWarehouseInventoryManagerWrite(principal, header.source);
        if (!Set.of("APPROVED", "IN_TRANSIT", "PARTIALLY_RECEIVED").contains(header.status))
            throw conflict("Only an approved transfer can be dispatched.");
        LinkedHashMap<UUID, BigDecimal> quantities = normalize(command.lines());
        String fingerprint = fingerprint(id, quantities, command.reason());
        var duplicate =
                jdbc.sql(
                                "SELECT id,request_fingerprint FROM warehouse_transfer_dispatches"
                                        + " WHERE idempotency_key=?")
                        .params(b(command.idempotencyKey()))
                        .query(
                                (r, n) ->
                                        new String[] {
                                            r.getBytes(1) == null
                                                    ? ""
                                                    : HexFormat.of().formatHex(r.getBytes(1)),
                                            r.getString(2)
                                        })
                        .optional()
                        .orElse(null);
        if (duplicate != null) {
            if (!duplicate[1].equals(fingerprint))
                throw conflict("Dispatch idempotency key conflicts with another request.");
            return get(principal, id);
        }
        List<Line> selected = lockLines(id, quantities.keySet());
        UUID dispatchId = UUID.randomUUID(),
                source = UUID.randomUUID(),
                correlationId = UUID.randomUUID();
        Timestamp now = Timestamp.from(clock.instant());
        jdbc.sql(
                        """
                        INSERT INTO warehouse_transfer_dispatches(id, transfer_id, dispatch_number, idempotency_key,
                            request_fingerprint, posted_by, reason, correlation_id, posted_at) VALUES(?, ?, ?, ?, ?, ?, ?,
                            ?, ?)\
                        """)
                .params(
                        b(dispatchId),
                        b(id),
                        "TD-" + dispatchId.toString().substring(0, 8).toUpperCase(Locale.ROOT),
                        b(command.idempotencyKey()),
                        fingerprint,
                        b(actor),
                        clean(command.reason()),
                        b(correlationId),
                        now)
                .update();
        jdbc.sql(
                        """
                        INSERT INTO inventory_source_documents(id, document_type, document_id) VALUES(?,'WAREHOUSE_TRANSFER_DISPATCH',
                            ?)\
                        """)
                .params(b(source), b(dispatchId))
                .update();
        for (Line line : selected) {
            BigDecimal quantity = quantities.get(line.id);
            Reservation r = reservation(line.id);
            if (r.remaining().compareTo(quantity) < 0)
                throw conflict("Dispatch exceeds active transfer reservation.");
            Stock s = stock(line.source);
            if (s.sellable.compareTo(quantity) < 0)
                throw conflict("Source sellable stock is insufficient.");
            var value = WeightedAverageCosting.issue(s.sellable, s.value, quantity);
            UUID dl = UUID.randomUUID();
            jdbc.sql(
                            """
                            INSERT INTO warehouse_transfer_dispatch_lines(id, dispatch_id, transfer_line_id, quantity,
                                carrying_value) VALUES(?, ?, ?, ?, ?)\
                            """)
                    .params(b(dl), b(dispatchId), b(line.id), quantity, value.valueDelta().negate())
                    .update();
            var movement =
                    posting.postTransferDispatch(
                            principal,
                            new InventoryPostingService.PostingCommand(
                                    line.source,
                                    header.source,
                                    UUID.nameUUIDFromBytes(
                                            (dispatchId + ":" + line.id)
                                                    .getBytes(StandardCharsets.UTF_8)),
                                    source,
                                    InventoryPostingService.MovementType.ISSUE,
                                    s.version,
                                    quantity.negate(),
                                    BigDecimal.ZERO,
                                    BigDecimal.ZERO,
                                    value.valueDelta(),
                                    correlationId,
                                    null,
                                    clean(command.reason())));
            jdbc.sql("UPDATE warehouse_transfer_dispatch_lines SET stock_movement_id=? WHERE id=?")
                    .params(b(movement.id()), b(dl))
                    .update();
            jdbc.sql(
                            """
                            UPDATE warehouse_transfer_lines
                            SET dispatched_quantity=dispatched_quantity+?, in_transit_value=in_transit_value+?,
                                version=version+1
                            WHERE id=?\
                            """)
                    .params(quantity, value.valueDelta().negate(), b(line.id))
                    .update();
            jdbc.sql(
                            """
                            UPDATE warehouse_transfer_reservations
                            SET dispatched_quantity=dispatched_quantity+?, status=IF(dispatched_quantity+released_quantity>=reserved_quantity,'CLOSED','ACTIVE'),
                                version=version+1
                            WHERE transfer_line_id=?
                            AND status='ACTIVE'\
                            """)
                    .params(quantity, b(line.id))
                    .update();
        }
        jdbc.sql("UPDATE warehouse_transfers SET status='IN_TRANSIT',version=version+1 WHERE id=?")
                .param(b(id))
                .update();
        event(
                actor,
                "WAREHOUSE:INVENTORY_MANAGER",
                header,
                "TRANSFER_DISPATCHED",
                Map.of("status", header.status),
                Map.of("status", "IN_TRANSIT"),
                clean(command.reason()));
        return get(principal, id);
    }

    public Transfer receive(Jwt principal, UUID id, Post command) {
        validatePost(command);
        Header header = lockTransfer(id);
        UUID actor = auth.requireWarehouseInventoryManagerWrite(principal, header.destination);
        if (!Set.of("IN_TRANSIT", "PARTIALLY_RECEIVED", "PARTIALLY_CANCELLED")
                .contains(header.status))
            throw conflict("No transfer quantity is awaiting receipt.");
        LinkedHashMap<UUID, BigDecimal> quantities = normalize(command.lines());
        String fingerprint = fingerprint(id, quantities, command.reason());
        var duplicate =
                jdbc.sql(
                                "SELECT request_fingerprint FROM warehouse_transfer_receipts WHERE"
                                        + " idempotency_key=?")
                        .param(b(command.idempotencyKey()))
                        .query(String.class)
                        .optional()
                        .orElse(null);
        if (duplicate != null) {
            if (!duplicate.equals(fingerprint))
                throw conflict("Receipt idempotency key conflicts with another request.");
            return get(principal, id);
        }
        List<Line> selected = lockLines(id, quantities.keySet());
        UUID receiptId = UUID.randomUUID(),
                source = UUID.randomUUID(),
                correlationId = UUID.randomUUID();
        Timestamp now = Timestamp.from(clock.instant());
        jdbc.sql(
                        """
                        INSERT INTO warehouse_transfer_receipts(id, transfer_id, receipt_number, idempotency_key,
                            request_fingerprint, received_by, reason, correlation_id, received_at) VALUES(?, ?, ?, ?, ?, ?,
                            ?, ?, ?)\
                        """)
                .params(
                        b(receiptId),
                        b(id),
                        "TRC-" + receiptId.toString().substring(0, 8).toUpperCase(Locale.ROOT),
                        b(command.idempotencyKey()),
                        fingerprint,
                        b(actor),
                        clean(command.reason()),
                        b(correlationId),
                        now)
                .update();
        jdbc.sql(
                        """
                        INSERT INTO inventory_source_documents(id, document_type, document_id) VALUES(?,'WAREHOUSE_TRANSFER_RECEIPT',
                            ?)\
                        """)
                .params(b(source), b(receiptId))
                .update();
        for (Line line : selected) {
            BigDecimal q = quantities.get(line.id);
            BigDecimal outstanding = line.dispatched.subtract(line.received);
            if (q.compareTo(outstanding) > 0)
                throw conflict("Receipt exceeds in-transit quantity.");
            Stock d = stock(line.destination);
            if (d.physical.signum() > 0 && (!d.valuation.equals("VALUED") || d.value == null))
                throw conflict(
                        "Destination stock has unknown carrying value; receipt cannot preserve"
                                + " total valuation safely.");
            BigDecimal proportional =
                    outstanding.compareTo(q) == 0
                            ? line.inTransitValue
                            : line.inTransitValue
                                    .multiply(q)
                                    .divide(outstanding, 6, java.math.RoundingMode.HALF_UP);
            UUID rl = UUID.randomUUID();
            jdbc.sql(
                            """
                            INSERT INTO warehouse_transfer_receipt_lines(id, receipt_id, transfer_line_id, quantity,
                                carrying_value) VALUES(?, ?, ?, ?, ?)\
                            """)
                    .params(b(rl), b(receiptId), b(line.id), q, proportional)
                    .update();
            var movement =
                    posting.postTransferReceipt(
                            principal,
                            new InventoryPostingService.PostingCommand(
                                    line.destination,
                                    header.destination,
                                    UUID.nameUUIDFromBytes(
                                            (receiptId + ":" + line.id)
                                                    .getBytes(StandardCharsets.UTF_8)),
                                    source,
                                    InventoryPostingService.MovementType.RECEIPT,
                                    d.version,
                                    q,
                                    BigDecimal.ZERO,
                                    BigDecimal.ZERO,
                                    proportional,
                                    correlationId,
                                    null,
                                    clean(command.reason())));
            jdbc.sql("UPDATE warehouse_transfer_receipt_lines SET stock_movement_id=? WHERE id=?")
                    .params(b(movement.id()), b(rl))
                    .update();
            jdbc.sql(
                            """
                            UPDATE warehouse_transfer_lines
                            SET received_quantity=received_quantity+?, in_transit_value=in_transit_value-?,
                                version=version+1
                            WHERE id=?\
                            """)
                    .params(q, proportional, b(line.id))
                    .update();
        }
        String next =
                jdbc.sql(
                                """
                                SELECT CASE WHEN SUM(requested_quantity-received_quantity-cancelled_quantity)=0
                                AND SUM(cancelled_quantity)>0 THEN 'PARTIALLY_CANCELLED' WHEN SUM(requested_quantity-received_quantity-cancelled_quantity)=0 THEN 'RECEIVED' WHEN SUM(received_quantity)>0 THEN 'PARTIALLY_RECEIVED' WHEN SUM(cancelled_quantity)>0 THEN 'PARTIALLY_CANCELLED' ELSE 'IN_TRANSIT' END
                                FROM warehouse_transfer_lines
                                WHERE transfer_id=?\
                                """)
                        .param(b(id))
                        .query(String.class)
                        .single();
        jdbc.sql("UPDATE warehouse_transfers SET status=?,version=version+1 WHERE id=?")
                .params(next, b(id))
                .update();
        event(
                actor,
                "WAREHOUSE:INVENTORY_MANAGER",
                header,
                "TRANSFER_RECEIVED",
                Map.of("status", header.status),
                Map.of("status", next),
                clean(command.reason()));
        return get(principal, id);
    }

    public Transfer cancel(Jwt principal, UUID id, VersionReason command) {
        validateVersion(command);
        Header header = lockTransfer(id);
        UUID actor = auth.requireWarehouseInventoryManagerWrite(principal, header.source);
        if (!Set.of("DRAFT", "PENDING_APPROVAL", "APPROVED", "IN_TRANSIT", "PARTIALLY_RECEIVED")
                        .contains(header.status)
                || header.version != command.expectedVersion())
            throw conflict("Transfer is stale or cannot be cancelled.");
        List<Line> lines = lines(id);
        for (Line line : lines) {
            BigDecimal outstanding =
                    line.requested.subtract(line.dispatched).subtract(line.cancelled);
            if (outstanding.signum() > 0)
                jdbc.sql(
                                """
                                UPDATE warehouse_transfer_lines
                                SET cancelled_quantity=cancelled_quantity+?, version=version+1
                                WHERE id=?\
                                """)
                        .params(outstanding, b(line.id))
                        .update();
        }
        release(id);
        boolean any = lines.stream().anyMatch(line -> line.dispatched.signum() > 0);
        String status = any ? "PARTIALLY_CANCELLED" : "CANCELLED";
        jdbc.sql(
                        "UPDATE warehouse_transfers SET status=?,cancel_reason=?,version=version+1"
                                + " WHERE id=? AND version=?")
                .params(status, clean(command.reason()), b(id), header.version)
                .update();
        event(
                actor,
                "WAREHOUSE:INVENTORY_MANAGER",
                header,
                "TRANSFER_CANCELLED",
                Map.of("status", header.status),
                Map.of("status", status),
                clean(command.reason()));
        return get(principal, id);
    }

    @Transactional
    public Transfer get(Jwt principal, UUID id) {
        Header header = readHeader(id);
        if (!auth.canReadWarehouse(principal, header.source)
                && !auth.canReadWarehouse(principal, header.destination))
            throw new AccessDeniedException("The requested action is not authorized.");
        return project(
                header,
                lines(id),
                auth.hasCapability(
                        principal, AuthorizationService.GlobalCapability.PURCHASE_COST_READ));
    }

    @Transactional
    public Page list(Jwt principal, UUID warehouse, String status, int page, int size) {
        if (warehouse == null) throw bad("warehouseId is required.");
        if (page < 0 || size < 1 || size > 100) throw bad("Invalid page or size.");
        auth.requireWarehouseRead(principal, warehouse);
        String st = status == null ? null : status.strip().toUpperCase(Locale.ROOT);
        String where =
                " WHERE (source_warehouse_id=? OR destination_warehouse_id=?) AND (? IS NULL OR"
                        + " status=?)";
        int total =
                jdbc.sql("SELECT COUNT(*) FROM warehouse_transfers" + where)
                        .params(b(warehouse), b(warehouse), st, st)
                        .query(Integer.class)
                        .single();
        List<Header> rows =
                jdbc.sql(
                                """
                                SELECT id, transfer_number, source_warehouse_id, destination_warehouse_id, status, created_by,
                                    reviewer_employee_id, reason, decision_reason, cancel_reason, correlation_id, created_at,
                                    version
                                FROM warehouse_transfers\
                                """
                                        + where
                                        + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?")
                        .params(
                                b(warehouse),
                                b(warehouse),
                                st,
                                st,
                                size,
                                Math.multiplyExact(size, page))
                        .query(WarehouseTransferService::header)
                        .list();
        boolean seeCost =
                auth.hasCapability(
                        principal, AuthorizationService.GlobalCapability.PURCHASE_COST_READ);
        var byTransfer = pageLines(rows);
        return new Page(
                rows.stream()
                        .map(
                                header ->
                                        project(
                                                header,
                                                byTransfer.getOrDefault(header.id, List.of()),
                                                seeCost))
                        .toList(),
                page,
                size,
                total,
                (int) Math.ceil((double) total / size));
    }

    public Adjustment submitAdjustment(Jwt principal, AdjustmentRequest command) {
        validateAdjustment(command);
        UUID actor = auth.requireWarehouseInventoryManagerWrite(principal, command.warehouseId());
        var prior =
                jdbc.sql(
                                """
                                SELECT id, maker_employee_id, mapping_id, warehouse_id, sellable_delta, damaged_delta,
                                    quarantined_delta, unit_cost, expected_balance_version, reason
                                FROM stock_adjustments
                                WHERE idempotency_key=?\
                                """)
                        .param(b(command.idempotencyKey()))
                        .query(
                                (r, n) ->
                                        new AdjustmentKey(
                                                u(r.getBytes(1)),
                                                u(r.getBytes(2)),
                                                u(r.getBytes(3)),
                                                u(r.getBytes(4)),
                                                r.getBigDecimal(5),
                                                r.getBigDecimal(6),
                                                r.getBigDecimal(7),
                                                r.getBigDecimal(8),
                                                r.getLong(9),
                                                r.getString(10)))
                        .optional()
                        .orElse(null);
        if (prior != null) {
            if (!prior.maker.equals(actor)
                    || !prior.mapping.equals(command.mappingId())
                    || !prior.warehouse.equals(command.warehouseId())
                    || prior.sellable.compareTo(command.sellableDelta()) != 0
                    || prior.damaged.compareTo(command.damagedDelta()) != 0
                    || prior.quarantined.compareTo(command.quarantinedDelta()) != 0
                    || !sameDecimal(prior.unitCost, command.unitCost())
                    || prior.balanceVersion != command.expectedBalanceVersion()
                    || !prior.reason.equals(clean(command.reason())))
                throw conflict("Adjustment idempotency key conflicts with another request.");
            return getAdjustment(principal, prior.id);
        }
        Stock s = lockStock(command.mappingId(), command.warehouseId());
        if (s.version != command.expectedBalanceVersion())
            throw conflict("Balance changed; reload and retry.");
        validateReservations(command.mappingId(), command.sellableDelta());
        UUID id = UUID.randomUUID(), correlationId = UUID.randomUUID();
        jdbc.sql(
                        """
                        INSERT INTO stock_adjustments(id, idempotency_key, mapping_id, warehouse_id, status,
                            sellable_delta, damaged_delta, quarantined_delta, unit_cost, expected_balance_version,
                            maker_employee_id, reason, correlation_id, created_at) VALUES(?, ?, ?, ?,'PENDING', ?, ?, ?, ?,
                            ?, ?, ?, ?, ?)\
                        """)
                .params(
                        b(id),
                        b(command.idempotencyKey()),
                        b(command.mappingId()),
                        b(command.warehouseId()),
                        command.sellableDelta(),
                        command.damagedDelta(),
                        command.quarantinedDelta(),
                        command.unitCost(),
                        command.expectedBalanceVersion(),
                        b(actor),
                        clean(command.reason()),
                        b(correlationId),
                        Timestamp.from(clock.instant()))
                .update();
        audit.recordStockAdjustmentChange(
                actor,
                "WAREHOUSE:INVENTORY_MANAGER",
                id,
                "STOCK_ADJUSTMENT_SUBMITTED",
                null,
                Map.of("status", "PENDING", "mappingId", command.mappingId().toString()),
                clean(command.reason()),
                correlationId);
        return getAdjustment(principal, id);
    }

    public Adjustment decideAdjustment(Jwt principal, UUID id, Decision command) {
        validateDecision(command);
        UUID reviewer = recentAdmin(principal);
        AdjustmentRow a =
                jdbc.sql(
                                """
                                SELECT id, mapping_id, warehouse_id, status, sellable_delta, damaged_delta, quarantined_delta,
                                    unit_cost, expected_balance_version, maker_employee_id, reviewer_employee_id, stock_movement_id,
                                    reason, decision_reason, correlation_id, created_at, decided_at, version
                                FROM stock_adjustments
                                WHERE id=? FOR UPDATE\
                                """)
                        .param(b(id))
                        .query((r, n) -> adjustmentRow(r, n))
                        .optional()
                        .orElseThrow(() -> notFound("Adjustment not found."));
        if (!a.status.equals("PENDING") || a.version != command.expectedVersion())
            throw conflict("Adjustment is stale or no longer pending.");
        if (reviewer.equals(a.maker))
            throw new AccessDeniedException("The requester cannot approve their own adjustment.");
        String outcome = command.outcome().toUpperCase(Locale.ROOT);
        if (!Set.of("APPROVED", "REJECTED").contains(outcome))
            throw bad("Decision must be APPROVED or REJECTED.");
        UUID movement = null;
        if (outcome.equals("APPROVED")) {
            Stock s = lockStock(a.mapping, a.warehouse);
            if (s.version != a.balanceVersion)
                throw conflict("Inventory changed; reject and submit a fresh adjustment.");
            validateReservations(a.mapping, a.sellable);
            var change =
                    InventoryAdjustmentCalculations.calculate(
                            s.physical, s.value, a.sellable, a.damaged, a.quarantined, a.unitCost);
            UUID source = UUID.randomUUID();
            jdbc.sql(
                            "INSERT INTO inventory_source_documents(id,document_type,document_id)"
                                    + " VALUES(?,'STOCK_ADJUSTMENT',?)")
                    .params(b(source), b(id))
                    .update();
            jdbc.sql(
                            """
                            UPDATE stock_adjustments
                            SET status='APPROVED', reviewer_employee_id=?, decision_reason=?, decided_at=?,
                                version=version+1
                            WHERE id=?\
                            """)
                    .params(
                            b(reviewer),
                            clean(command.reason()),
                            Timestamp.from(clock.instant()),
                            b(id))
                    .update();
            var posted =
                    posting.postApprovedAdjustment(
                            principal,
                            new InventoryPostingService.PostingCommand(
                                    a.mapping,
                                    a.warehouse,
                                    a.id,
                                    source,
                                    InventoryPostingService.MovementType.ADJUSTMENT,
                                    s.version,
                                    a.sellable,
                                    a.damaged,
                                    a.quarantined,
                                    change.carryingValueDelta(),
                                    a.correlation,
                                    null,
                                    a.reason));
            movement = posted.id();
            jdbc.sql("UPDATE stock_adjustments SET stock_movement_id=? WHERE id=?")
                    .params(b(movement), b(id))
                    .update();
        } else
            jdbc.sql(
                            """
                            UPDATE stock_adjustments
                            SET status='REJECTED', reviewer_employee_id=?, decision_reason=?, decided_at=?,
                                version=version+1
                            WHERE id=?\
                            """)
                    .params(
                            b(reviewer),
                            clean(command.reason()),
                            Timestamp.from(clock.instant()),
                            b(id))
                    .update();
        audit.recordStockAdjustmentChange(
                reviewer,
                "SUPER_ADMIN:GLOBAL",
                id,
                "STOCK_ADJUSTMENT_" + outcome,
                Map.of("status", "PENDING"),
                Map.of(
                        "status",
                        outcome,
                        "stockMovementId",
                        movement == null ? "none" : movement.toString()),
                clean(command.reason()),
                a.correlation);
        return getAdjustment(principal, id);
    }

    @Transactional
    public Adjustment getAdjustment(Jwt principal, UUID id) {
        AdjustmentRow a = readAdjustment(id);
        auth.requireWarehouseRead(principal, a.warehouse);
        return project(
                a,
                auth.hasCapability(
                        principal, AuthorizationService.GlobalCapability.PURCHASE_COST_READ));
    }

    @Transactional
    public AdjustmentPage listAdjustments(
            Jwt p, UUID warehouse, String status, int page, int size) {
        if (warehouse == null) throw bad("warehouseId is required.");
        auth.requireWarehouseRead(p, warehouse);
        if (page < 0 || size < 1 || size > 100) throw bad("Invalid page or size.");
        String st = status == null ? null : status.strip().toUpperCase(Locale.ROOT);
        String where = " WHERE warehouse_id=? AND (? IS NULL OR status=?)";
        int total =
                jdbc.sql("SELECT COUNT(*) FROM stock_adjustments" + where)
                        .params(b(warehouse), st, st)
                        .query(Integer.class)
                        .single();
        boolean seeCost =
                auth.hasCapability(p, AuthorizationService.GlobalCapability.PURCHASE_COST_READ);
        List<Adjustment> rows =
                jdbc.sql(
                                """
                                SELECT id, mapping_id, warehouse_id, status, sellable_delta, damaged_delta, quarantined_delta,
                                    unit_cost, expected_balance_version, maker_employee_id, reviewer_employee_id, stock_movement_id,
                                    reason, decision_reason, correlation_id, created_at, decided_at, version
                                FROM stock_adjustments\
                                """
                                        + where
                                        + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?")
                        .params(b(warehouse), st, st, size, Math.multiplyExact(page, size))
                        .query((r, n) -> project(adjustmentRow(r, n), seeCost))
                        .list();
        return new AdjustmentPage(rows, page, size, total, (int) Math.ceil((double) total / size));
    }

    private void validateReservations(UUID mapping, BigDecimal sellableDelta) {
        if (sellableDelta.signum() < 0) {
            BigDecimal reserved = reserved(mapping);
            BigDecimal s =
                    jdbc.sql("SELECT sellable_quantity FROM inventory_balances WHERE mapping_id=?")
                            .param(b(mapping))
                            .query(BigDecimal.class)
                            .single();
            if (s.add(sellableDelta).compareTo(reserved) < 0)
                throw conflict(
                        "Adjustment would consume stock reserved for sales orders or transfers.");
        }
    }

    private void release(UUID id) {
        jdbc.sql(
                        """
                        UPDATE warehouse_transfer_reservations
                        SET released_quantity=reserved_quantity-dispatched_quantity, status='CLOSED',
                            version=version+1
                        WHERE transfer_id=?
                        AND status='ACTIVE'\
                        """)
                .param(b(id))
                .update();
    }

    private BigDecimal reserved(UUID mapping) {
        return jdbc.sql(
                        """
                        SELECT (SELECT COALESCE(SUM(reserved_quantity-dispatched_quantity-released_quantity),0)
                        FROM inventory_reservations
                        WHERE mapping_id=?
                        AND status='ACTIVE')+(SELECT COALESCE(SUM(reserved_quantity-dispatched_quantity-released_quantity),0)
                        FROM warehouse_transfer_reservations
                        WHERE mapping_id=?
                        AND status='ACTIVE')\
                        """)
                .params(b(mapping), b(mapping))
                .query(BigDecimal.class)
                .single();
    }

    private Stock lockStock(UUID mapping, UUID warehouse) {
        return jdbc.sql(
                        """
                        SELECT b.sellable_quantity, b.damaged_quantity, b.quarantined_quantity, b.physical_quantity,
                            b.valuation_status, b.carrying_value, b.version
                        FROM inventory_balances b
                        JOIN product_warehouse_mappings m ON m.id=b.mapping_id
                        WHERE b.mapping_id=?
                        AND m.warehouse_id=? FOR UPDATE\
                        """)
                .params(b(mapping), b(warehouse))
                .query(WarehouseTransferService::stockRow)
                .optional()
                .orElseThrow(() -> notFound("Inventory balance not found."));
    }

    private Stock stock(UUID mapping) {
        return jdbc.sql(
                        """
                        SELECT sellable_quantity, damaged_quantity, quarantined_quantity, physical_quantity,
                            valuation_status, carrying_value, version
                        FROM inventory_balances
                        WHERE mapping_id=? FOR UPDATE\
                        """)
                .param(b(mapping))
                .query(WarehouseTransferService::stockRow)
                .optional()
                .orElseThrow(() -> notFound("Inventory balance not found."));
    }

    private void lockWarehouse(UUID id) {
        jdbc.sql("SELECT lifecycle_status,safety_restriction FROM warehouses WHERE id=? FOR UPDATE")
                .param(b(id))
                .query(
                        (r, n) -> {
                            if (!"ACTIVE".equals(r.getString(1)) || r.getString(2) != null)
                                throw conflict(
                                        "Transfer warehouse is inactive or safety-restricted.");
                            return true;
                        })
                .optional()
                .orElseThrow(() -> notFound("Warehouse not found."));
    }

    private Reservation reservation(UUID line) {
        return jdbc.sql(
                        """
                        SELECT reserved_quantity, dispatched_quantity, released_quantity
                        FROM warehouse_transfer_reservations
                        WHERE transfer_line_id=?
                        AND status='ACTIVE' FOR UPDATE\
                        """)
                .param(b(line))
                .query(
                        (r, n) ->
                                new Reservation(
                                        r.getBigDecimal(1), r.getBigDecimal(2), r.getBigDecimal(3)))
                .optional()
                .orElseThrow(() -> conflict("Active transfer reservation is missing."));
    }

    private Header lockTransfer(UUID id) {
        return jdbc.sql(
                        """
                        SELECT id, transfer_number, source_warehouse_id, destination_warehouse_id, status, created_by,
                            reviewer_employee_id, reason, decision_reason, cancel_reason, correlation_id, created_at,
                            version
                        FROM warehouse_transfers
                        WHERE id=? FOR UPDATE\
                        """)
                .param(b(id))
                .query(WarehouseTransferService::header)
                .optional()
                .orElseThrow(() -> notFound("Transfer not found."));
    }

    private Header readHeader(UUID id) {
        return jdbc.sql(
                        """
                        SELECT id, transfer_number, source_warehouse_id, destination_warehouse_id, status, created_by,
                            reviewer_employee_id, reason, decision_reason, cancel_reason, correlation_id, created_at,
                            version
                        FROM warehouse_transfers
                        WHERE id=?\
                        """)
                .param(b(id))
                .query(WarehouseTransferService::header)
                .optional()
                .orElseThrow(() -> notFound("Transfer not found."));
    }

    private Map<UUID, List<Line>> pageLines(List<Header> headers) {
        if (headers.isEmpty()) return Map.of();
        // Only expand IDs from the authorized page (at most 100).
        var ids = headers.stream().map(header -> b(header.id)).toList();
        return jdbc.sql(
                        """
                        SELECT transfer_id, id, product_id, source_mapping_id, destination_mapping_id,
                               requested_quantity, dispatched_quantity, received_quantity, cancelled_quantity, in_transit_value
                        FROM warehouse_transfer_lines
                        WHERE transfer_id IN (:ids)
                        ORDER BY transfer_id, id
                        """)
                .param("ids", ids)
                .query(
                        rs -> {
                            Map<UUID, List<Line>> grouped = new HashMap<>();
                            while (rs.next()) {
                                UUID transferId = u(rs.getBytes("transfer_id"));
                                grouped.computeIfAbsent(transferId, key -> new ArrayList<>())
                                        .add(line(rs, rs.getRow()));
                            }
                            return grouped;
                        });
    }

    private List<Line> lines(UUID id) {
        return jdbc.sql(
                        """
                        SELECT id, product_id, source_mapping_id, destination_mapping_id, requested_quantity,
                            dispatched_quantity, received_quantity, cancelled_quantity, in_transit_value
                        FROM warehouse_transfer_lines
                        WHERE transfer_id=?
                        ORDER BY id\
                        """)
                .param(b(id))
                .query(WarehouseTransferService::line)
                .list();
    }

    private boolean sameTransferLines(UUID id, List<TransferLineRequest> requested) {
        if (requested == null) return false;
        List<Line> existing = lines(id);
        if (existing.size() != requested.size()) return false;
        Map<UUID, BigDecimal> actual = new HashMap<>();
        for (TransferLineRequest line : requested) {
            if (line == null
                    || line.productId() == null
                    || line.quantity() == null
                    || actual.put(line.productId(), line.quantity()) != null) return false;
        }
        for (Line line : existing) {
            BigDecimal quantity = actual.remove(line.product);
            if (quantity == null || quantity.compareTo(line.requested) != 0) return false;
        }
        return actual.isEmpty();
    }

    private List<Line> lockLines(UUID id, Set<UUID> ids) {
        List<Line> all = lines(id);
        if (!all.stream()
                .map(x -> x.id)
                .collect(java.util.stream.Collectors.toSet())
                .containsAll(ids)) throw notFound("Transfer line not found.");
        return all.stream()
                .filter(x -> ids.contains(x.id))
                .sorted(Comparator.comparing(x -> x.id))
                .toList();
    }

    private AdjustmentRow readAdjustment(UUID id) {
        return jdbc.sql(
                        """
                        SELECT id, mapping_id, warehouse_id, status, sellable_delta, damaged_delta, quarantined_delta,
                            unit_cost, expected_balance_version, maker_employee_id, reviewer_employee_id, stock_movement_id,
                            reason, decision_reason, correlation_id, created_at, decided_at, version
                        FROM stock_adjustments
                        WHERE id=?\
                        """)
                .param(b(id))
                .query((r, n) -> adjustmentRow(r, n))
                .optional()
                .orElseThrow(() -> notFound("Adjustment not found."));
    }

    private void event(
            UUID actor,
            String context,
            Header h,
            String action,
            Map<String, ?> before,
            Map<String, ?> after,
            String reason) {
        audit.recordWarehouseTransferEvent(
                actor, context, h.id, action, before, after, reason, h.correlation);
    }

    private UUID recentAdmin(Jwt p) {
        UUID actor = auth.requireSuperAdminGlobal(p);
        Long v = p.getClaim("authorization_version");
        UUID sid;
        try {
            sid = UUID.fromString(p.getClaimAsString("sid"));
        } catch (RuntimeException e) {
            throw denied();
        }
        if (v == null || !sessions.isRecentlyAuthenticated(sid, actor, v, REAUTH_WINDOW))
            throw denied();
        return actor;
    }

    private Transfer project(Header h, List<Line> lines, boolean seeCost) {
        List<TransferLine> out =
                lines.stream()
                        .map(
                                l ->
                                        new TransferLine(
                                                l.id,
                                                l.product,
                                                l.source,
                                                l.destination,
                                                l.requested,
                                                l.dispatched,
                                                l.received,
                                                l.cancelled,
                                                seeCost ? l.inTransitValue : null))
                        .toList();
        return new Transfer(
                h.id,
                h.number,
                h.source,
                h.destination,
                h.status,
                h.maker,
                h.reviewer,
                h.reason,
                h.decision,
                h.cancel,
                h.created,
                h.version,
                out);
    }

    private static Header header(java.sql.ResultSet r, int n) throws java.sql.SQLException {
        Timestamp t = r.getTimestamp("created_at");
        return new Header(
                u(r.getBytes("id")),
                r.getString("transfer_number"),
                u(r.getBytes("source_warehouse_id")),
                u(r.getBytes("destination_warehouse_id")),
                r.getString("status"),
                u(r.getBytes("created_by")),
                u(r.getBytes("reviewer_employee_id")),
                r.getString("reason"),
                r.getString("decision_reason"),
                r.getString("cancel_reason"),
                u(r.getBytes("correlation_id")),
                t.toInstant(),
                r.getLong("version"));
    }

    private static Line line(java.sql.ResultSet r, int n) throws java.sql.SQLException {
        return new Line(
                u(r.getBytes("id")),
                u(r.getBytes("product_id")),
                u(r.getBytes("source_mapping_id")),
                u(r.getBytes("destination_mapping_id")),
                r.getBigDecimal("requested_quantity"),
                r.getBigDecimal("dispatched_quantity"),
                r.getBigDecimal("received_quantity"),
                r.getBigDecimal("cancelled_quantity"),
                r.getBigDecimal("in_transit_value"));
    }

    private static Stock stockRow(java.sql.ResultSet r, int n) throws java.sql.SQLException {
        return new Stock(
                r.getBigDecimal(1),
                r.getBigDecimal(2),
                r.getBigDecimal(3),
                r.getBigDecimal(4),
                r.getString(5),
                r.getBigDecimal(6),
                r.getLong(7));
    }

    private AdjustmentRow adjustmentRow(java.sql.ResultSet r, int n) throws java.sql.SQLException {
        Timestamp ct = r.getTimestamp("created_at"), dt = r.getTimestamp("decided_at");
        return new AdjustmentRow(
                u(r.getBytes("id")),
                u(r.getBytes("mapping_id")),
                u(r.getBytes("warehouse_id")),
                r.getString("status"),
                r.getBigDecimal("sellable_delta"),
                r.getBigDecimal("damaged_delta"),
                r.getBigDecimal("quarantined_delta"),
                r.getBigDecimal("unit_cost"),
                r.getLong("expected_balance_version"),
                u(r.getBytes("maker_employee_id")),
                u(r.getBytes("reviewer_employee_id")),
                u(r.getBytes("stock_movement_id")),
                r.getString("reason"),
                r.getString("decision_reason"),
                u(r.getBytes("correlation_id")),
                ct.toInstant(),
                dt == null ? null : dt.toInstant(),
                r.getLong("version"));
    }

    private Adjustment project(AdjustmentRow a, boolean cost) {
        return new Adjustment(
                a.id,
                a.mapping,
                a.warehouse,
                a.status,
                a.sellable,
                a.damaged,
                a.quarantined,
                cost ? a.unitCost : null,
                a.balanceVersion,
                a.maker,
                a.reviewer,
                a.movement,
                a.reason,
                a.decision,
                a.created,
                a.decided,
                a.version);
    }

    private static LinkedHashMap<UUID, BigDecimal> normalize(List<PostLine> lines) {
        if (lines == null || lines.isEmpty()) throw bad("At least one transfer line is required.");
        LinkedHashMap<UUID, BigDecimal> out = new LinkedHashMap<>();
        for (PostLine l : lines) {
            if (l == null
                    || l.transferLineId() == null
                    || l.quantity() == null
                    || l.quantity().signum() <= 0
                    || out.putIfAbsent(l.transferLineId(), l.quantity()) != null)
                throw bad("Transfer lines must be unique and have positive quantities.");
        }
        return out;
    }

    private static String fingerprint(UUID id, Map<UUID, BigDecimal> lines, String reason) {
        try {
            String value =
                    id
                            + "|"
                            + lines.entrySet().stream()
                                    .sorted(Map.Entry.comparingByKey())
                                    .map(
                                            e ->
                                                    e.getKey()
                                                            + ":"
                                                            + e.getValue()
                                                                    .stripTrailingZeros()
                                                                    .toPlainString())
                                    .reduce((a, b) -> a + "|" + b)
                                    .orElse("")
                            + "|"
                            + clean(reason);
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void validateCreate(Create c) {
        if (c == null
                || c.idempotencyKey() == null
                || c.sourceWarehouseId() == null
                || c.destinationWarehouseId() == null
                || c.lines() == null
                || c.lines().isEmpty()
                || c.reason() == null
                || c.reason().isBlank()
                || c.reason().strip().length() > 1000)
            throw bad("Valid warehouses, lines, idempotency key and reason are required.");
    }

    private static void validateVersion(VersionReason c) {
        if (c == null
                || c.expectedVersion() < 0
                || c.reason() == null
                || c.reason().isBlank()
                || c.reason().strip().length() > 1000)
            throw bad("Expected version and reason are required.");
    }

    private static void validateDecision(Decision c) {
        if (c == null
                || c.outcome() == null
                || c.expectedVersion() < 0
                || c.reason() == null
                || c.reason().isBlank()
                || c.reason().strip().length() > 1000)
            throw bad("Decision, expected version and reason are required.");
    }

    private static void validatePost(Post c) {
        if (c == null
                || c.idempotencyKey() == null
                || c.lines() == null
                || c.reason() == null
                || c.reason().isBlank()
                || c.reason().strip().length() > 1000)
            throw bad("Idempotency key, lines and reason are required.");
    }

    private static void validateAdjustment(AdjustmentRequest c) {
        if (c == null
                || c.mappingId() == null
                || c.warehouseId() == null
                || c.idempotencyKey() == null
                || c.expectedBalanceVersion() < 0
                || c.sellableDelta() == null
                || c.damagedDelta() == null
                || c.quarantinedDelta() == null
                || c.sellableDelta().signum() == 0
                        && c.damagedDelta().signum() == 0
                        && c.quarantinedDelta().signum() == 0
                || c.reason() == null
                || c.reason().isBlank()
                || c.reason().strip().length() > 1000)
            throw bad(
                    "A non-zero stock adjustment with reason, version and idempotency key is"
                            + " required.");
    }

    private static String clean(String s) {
        return s.strip();
    }

    private static boolean sameDecimal(BigDecimal left, BigDecimal right) {
        return left == null ? right == null : right != null && left.compareTo(right) == 0;
    }

    private static byte[] b(UUID x) {
        return x == null
                ? null
                : ByteBuffer.allocate(16)
                        .putLong(x.getMostSignificantBits())
                        .putLong(x.getLeastSignificantBits())
                        .array();
    }

    private static UUID u(byte[] x) {
        if (x == null) return null;
        ByteBuffer z = ByteBuffer.wrap(x);
        return new UUID(z.getLong(), z.getLong());
    }

    private static ResponseStatusException bad(String s) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, s);
    }

    private static ResponseStatusException conflict(String s) {
        return new ResponseStatusException(HttpStatus.CONFLICT, s);
    }

    private static ResponseStatusException notFound(String s) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, s);
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("The requested action is not authorized.");
    }

    private record MappingPair(UUID source, UUID destination) {}

    private record Header(
            UUID id,
            String number,
            UUID source,
            UUID destination,
            String status,
            UUID maker,
            UUID reviewer,
            String reason,
            String decision,
            String cancel,
            UUID correlation,
            java.time.Instant created,
            long version) {}

    private record Line(
            UUID id,
            UUID product,
            UUID source,
            UUID destination,
            BigDecimal requested,
            BigDecimal dispatched,
            BigDecimal received,
            BigDecimal cancelled,
            BigDecimal inTransitValue) {}

    private record Stock(
            BigDecimal sellable,
            BigDecimal damaged,
            BigDecimal quarantined,
            BigDecimal physical,
            String valuation,
            BigDecimal value,
            long version) {}

    private record Reservation(BigDecimal reserved, BigDecimal dispatched, BigDecimal released) {
        BigDecimal remaining() {
            return reserved.subtract(dispatched).subtract(released);
        }
    }

    private record AdjustmentRow(
            UUID id,
            UUID mapping,
            UUID warehouse,
            String status,
            BigDecimal sellable,
            BigDecimal damaged,
            BigDecimal quarantined,
            BigDecimal unitCost,
            long balanceVersion,
            UUID maker,
            UUID reviewer,
            UUID movement,
            String reason,
            String decision,
            UUID correlation,
            java.time.Instant created,
            java.time.Instant decided,
            long version) {}

    private record PriorTransfer(
            UUID id, UUID maker, UUID source, UUID destination, String reason) {}

    private record AdjustmentKey(
            UUID id,
            UUID maker,
            UUID mapping,
            UUID warehouse,
            BigDecimal sellable,
            BigDecimal damaged,
            BigDecimal quarantined,
            BigDecimal unitCost,
            long balanceVersion,
            String reason) {}

    public record Create(
            UUID idempotencyKey,
            UUID sourceWarehouseId,
            UUID destinationWarehouseId,
            List<TransferLineRequest> lines,
            String reason) {}

    public record TransferLineRequest(UUID productId, BigDecimal quantity) {}

    public record VersionReason(long expectedVersion, String reason) {}

    public record Decision(String outcome, long expectedVersion, String reason) {}

    public record Post(UUID idempotencyKey, List<PostLine> lines, String reason) {}

    public record PostLine(UUID transferLineId, BigDecimal quantity) {}

    public record AdjustmentRequest(
            UUID idempotencyKey,
            UUID mappingId,
            UUID warehouseId,
            long expectedBalanceVersion,
            BigDecimal sellableDelta,
            BigDecimal damagedDelta,
            BigDecimal quarantinedDelta,
            BigDecimal unitCost,
            String reason) {}

    public record Transfer(
            UUID id,
            String transferNumber,
            UUID sourceWarehouseId,
            UUID destinationWarehouseId,
            String status,
            UUID makerId,
            UUID reviewerId,
            String reason,
            String decisionReason,
            String cancelReason,
            java.time.Instant createdAt,
            long version,
            List<TransferLine> lines) {}

    public record TransferLine(
            UUID id,
            UUID productId,
            UUID sourceMappingId,
            UUID destinationMappingId,
            BigDecimal requestedQuantity,
            BigDecimal dispatchedQuantity,
            BigDecimal receivedQuantity,
            BigDecimal cancelledQuantity,
            BigDecimal inTransitValue) {}

    public record Page(
            List<Transfer> content, int page, int size, int totalElements, int totalPages) {}

    public record Adjustment(
            UUID id,
            UUID mappingId,
            UUID warehouseId,
            String status,
            BigDecimal sellableDelta,
            BigDecimal damagedDelta,
            BigDecimal quarantinedDelta,
            BigDecimal unitCost,
            long expectedBalanceVersion,
            UUID makerId,
            UUID reviewerId,
            UUID stockMovementId,
            String reason,
            String decisionReason,
            java.time.Instant createdAt,
            java.time.Instant decidedAt,
            long version) {}

    public record AdjustmentPage(
            List<Adjustment> content, int page, int size, int totalElements, int totalPages) {}
}
