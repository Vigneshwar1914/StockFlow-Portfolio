package com.stockflow.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.stockflow.platform.database.TestDatabaseGuard;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class WarehouseTransferAndAdjustmentIT {
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    org.springframework.jdbc.core.simple.JdbcClient client;

    @Test
    @Transactional
    void transferPageReadsLinesOnceAndSkipsEmptyPages() {
        Fixture f = fixture();
        var drafts = new java.util.ArrayList<WarehouseTransferService.Transfer>();
        for (int quantity = 1; quantity <= 3; quantity++) {
            drafts.add(
                    service.create(
                            f.sourceManager,
                            new WarehouseTransferService.Create(
                                    UUID.randomUUID(),
                                    f.source,
                                    f.destination,
                                    List.of(
                                            new WarehouseTransferService.TransferLineRequest(
                                                    f.product, BigDecimal.valueOf(quantity))),
                                    "Page fixture")));
        }
        org.mockito.Mockito.clearInvocations(client);
        var page = service.list(f.sourceManager, f.source, "draft", 0, 3);
        assertThat(page.content()).containsExactlyInAnyOrderElementsOf(drafts);
        assertThat(page.totalElements()).isEqualTo(3);
        org.mockito.Mockito.verify(client)
                .sql(org.mockito.ArgumentMatchers.contains("FROM warehouse_transfer_lines"));
        org.mockito.Mockito.clearInvocations(client);
        assertThat(service.list(f.sourceManager, f.source, "draft", 1, 3).content()).isEmpty();
        org.mockito.Mockito.verify(client, org.mockito.Mockito.never())
                .sql(org.mockito.ArgumentMatchers.contains("FROM warehouse_transfer_lines"));
        assertThat(service.list(f.destinationManager, f.destination, "draft", 1, 2).content())
                .containsExactly(page.content().getLast());
        assertThatThrownBy(() -> service.list(f.unrelated, f.source, null, 0, 3))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired ProductWarehouseMappingService mappings;
    @Autowired WarehouseTransferService service;
    @Autowired InventoryQueryService inventory;

    @Test
    @Transactional
    void transferReservesDispatchesAndReceivesAtCarryingValueWithDestinationScope() {
        Fixture f = fixture();
        var createCommand =
                new WarehouseTransferService.Create(
                        UUID.randomUUID(),
                        f.source,
                        f.destination,
                        List.of(
                                new WarehouseTransferService.TransferLineRequest(
                                        f.product, bd("8"))),
                        "Rebalance seasonal stock");
        var created = service.create(f.sourceManager, createCommand);
        assertThat(service.create(f.sourceManager, createCommand).id()).isEqualTo(created.id());
        var pending =
                service.submit(
                        f.sourceManager,
                        created.id(),
                        new WarehouseTransferService.VersionReason(
                                created.version(), "Submit stock transfer"));
        assertThat(inventory.balances(f.sourceManager, f.source, 0, 50).content())
                .anySatisfy(
                        b -> {
                            assertThat(b.availableQuantity()).isEqualByComparingTo("2");
                        });
        assertThatThrownBy(() -> service.get(f.unrelated, created.id()))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThatThrownBy(
                        () ->
                                service.decide(
                                        f.sourceManager,
                                        created.id(),
                                        new WarehouseTransferService.Decision(
                                                "APPROVED",
                                                pending.version(),
                                                "Maker cannot approve")))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        var approved =
                service.decide(
                        f.admin,
                        created.id(),
                        new WarehouseTransferService.Decision(
                                "APPROVED", pending.version(), "Independent approval"));
        UUID line = approved.lines().getFirst().id();
        UUID firstDispatchKey = UUID.randomUUID();
        var firstDispatch =
                new WarehouseTransferService.Post(
                        firstDispatchKey,
                        List.of(new WarehouseTransferService.PostLine(line, bd("5"))),
                        "Dispatch first lot");
        var dispatched = service.dispatch(f.sourceManager, approved.id(), firstDispatch);
        assertThat(
                        service.dispatch(f.sourceManager, approved.id(), firstDispatch)
                                .lines()
                                .getFirst()
                                .dispatchedQuantity())
                .isEqualByComparingTo("5");
        assertThat(dispatched.status()).isEqualTo("IN_TRANSIT");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT sellable_quantity FROM inventory_balances WHERE"
                                        + " mapping_id=?",
                                BigDecimal.class,
                                b(f.sourceMapping)))
                .isEqualByComparingTo("5");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT carrying_value FROM inventory_balances WHERE mapping_id=?",
                                BigDecimal.class,
                                b(f.sourceMapping)))
                .isEqualByComparingTo("50");
        assertThatThrownBy(
                        () ->
                                service.receive(
                                        f.sourceOnlyManager,
                                        dispatched.id(),
                                        new WarehouseTransferService.Post(
                                                UUID.randomUUID(),
                                                List.of(
                                                        new WarehouseTransferService.PostLine(
                                                                line, bd("1"))),
                                                "Wrong warehouse")))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        UUID firstReceiptKey = UUID.randomUUID();
        var firstReceipt =
                new WarehouseTransferService.Post(
                        firstReceiptKey,
                        List.of(new WarehouseTransferService.PostLine(line, bd("3"))),
                        "Receive partial load");
        var partial = service.receive(f.destinationManager, dispatched.id(), firstReceipt);
        assertThat(
                        service.receive(f.destinationManager, dispatched.id(), firstReceipt)
                                .lines()
                                .getFirst()
                                .receivedQuantity())
                .isEqualByComparingTo("3");
        assertThat(partial.status()).isEqualTo("PARTIALLY_RECEIVED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT carrying_value FROM inventory_balances WHERE mapping_id=?",
                                BigDecimal.class,
                                b(f.destinationMapping)))
                .isEqualByComparingTo("30.000000");
        var remainderDispatch =
                service.dispatch(
                        f.sourceManager,
                        partial.id(),
                        new WarehouseTransferService.Post(
                                UUID.randomUUID(),
                                List.of(new WarehouseTransferService.PostLine(line, bd("3"))),
                                "Dispatch remainder"));
        var complete =
                service.receive(
                        f.destinationManager,
                        remainderDispatch.id(),
                        new WarehouseTransferService.Post(
                                UUID.randomUUID(),
                                List.of(new WarehouseTransferService.PostLine(line, bd("5"))),
                                "Receive last quantity"));
        assertThat(complete.status()).isEqualTo("RECEIVED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT carrying_value FROM inventory_balances WHERE mapping_id=?",
                                BigDecimal.class,
                                b(f.destinationMapping)))
                .isEqualByComparingTo("80.000000");
        assertThat(
                        jdbc.queryForObject(
                                """
                                SELECT COUNT(*)
                                FROM stock_movements
                                WHERE mapping_id IN (?, ?)
                                AND movement_type IN ('ISSUE','RECEIPT')\
                                """,
                                Integer.class,
                                b(f.sourceMapping),
                                b(f.destinationMapping)))
                .isEqualTo(4);
        assertThat(
                        jdbc.queryForObject(
                                """
                                SELECT COUNT(*)
                                FROM business_audit_events
                                WHERE resource_type='WAREHOUSE_TRANSFER_EVENT'
                                AND resource_id=?\
                                """,
                                Integer.class,
                                b(created.id())))
                .isGreaterThanOrEqualTo(5);
    }

    @Test
    @Transactional
    void cancellationReleasesOnlyUndispatchedReservationAndAllowsInTransitReceipt() {
        Fixture f = fixture();
        var draft =
                service.create(
                        f.sourceManager,
                        new WarehouseTransferService.Create(
                                UUID.randomUUID(),
                                f.source,
                                f.destination,
                                List.of(
                                        new WarehouseTransferService.TransferLineRequest(
                                                f.product, bd("8"))),
                                "Cancel unshipped balance"));
        var pending =
                service.submit(
                        f.sourceManager,
                        draft.id(),
                        new WarehouseTransferService.VersionReason(
                                draft.version(), "Reserve full transfer"));
        var approved =
                service.decide(
                        f.admin,
                        draft.id(),
                        new WarehouseTransferService.Decision(
                                "APPROVED", pending.version(), "Independent approval"));
        UUID line = approved.lines().getFirst().id();
        var dispatched =
                service.dispatch(
                        f.sourceManager,
                        draft.id(),
                        new WarehouseTransferService.Post(
                                UUID.randomUUID(),
                                List.of(new WarehouseTransferService.PostLine(line, bd("3"))),
                                "Ship available amount"));
        var cancelled =
                service.cancel(
                        f.sourceManager,
                        draft.id(),
                        new WarehouseTransferService.VersionReason(
                                dispatched.version(), "Cancel remaining not shipped"));
        assertThat(cancelled.status()).isEqualTo("PARTIALLY_CANCELLED");
        assertThat(
                        jdbc.queryForObject(
                                """
                                SELECT COALESCE(SUM(reserved_quantity-dispatched_quantity-released_quantity),0)
                                FROM warehouse_transfer_reservations
                                WHERE mapping_id=?\
                                """,
                                BigDecimal.class,
                                b(f.sourceMapping)))
                .isEqualByComparingTo("0");
        var received =
                service.receive(
                        f.destinationManager,
                        draft.id(),
                        new WarehouseTransferService.Post(
                                UUID.randomUUID(),
                                List.of(new WarehouseTransferService.PostLine(line, bd("3"))),
                                "Receive dispatched units"));
        assertThat(received.status()).isEqualTo("PARTIALLY_CANCELLED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT carrying_value FROM inventory_balances WHERE mapping_id=?",
                                BigDecimal.class,
                                b(f.destinationMapping)))
                .isEqualByComparingTo("30.000000");
    }

    @Test
    void concurrentTransferSubmissionsCannotReserveTheSameStock() throws Exception {
        Fixture f = fixture();
        UUID firstId = null, secondId = null;
        try {
            var first =
                    service.create(
                            f.sourceManager,
                            new WarehouseTransferService.Create(
                                    UUID.randomUUID(),
                                    f.source,
                                    f.destination,
                                    List.of(
                                            new WarehouseTransferService.TransferLineRequest(
                                                    f.product, bd("7"))),
                                    "Race transfer one"));
            firstId = first.id();
            var second =
                    service.create(
                            f.sourceManager,
                            new WarehouseTransferService.Create(
                                    UUID.randomUUID(),
                                    f.source,
                                    f.destination,
                                    List.of(
                                            new WarehouseTransferService.TransferLineRequest(
                                                    f.product, bd("7"))),
                                    "Race transfer two"));
            secondId = second.id();
            CyclicBarrier barrier = new CyclicBarrier(2);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var a =
                        pool.submit(
                                () ->
                                        submitAtBarrier(
                                                barrier,
                                                f.sourceManager,
                                                first.id(),
                                                first.version()));
                var b =
                        pool.submit(
                                () ->
                                        submitAtBarrier(
                                                barrier,
                                                f.sourceManager2,
                                                second.id(),
                                                second.version()));
                assertThat(List.of(a.get(45, TimeUnit.SECONDS), b.get(45, TimeUnit.SECONDS)))
                        .containsExactlyInAnyOrder("SUBMITTED", "CONFLICT");
            }
            assertThat(
                            jdbc.queryForObject(
                                    """
                                    SELECT COALESCE(SUM(reserved_quantity-dispatched_quantity-released_quantity),0)
                                    FROM warehouse_transfer_reservations
                                    WHERE mapping_id=?
                                    AND status='ACTIVE'\
                                    """,
                                    BigDecimal.class,
                                    b(f.sourceMapping)))
                    .isEqualByComparingTo("7");
        } finally {
            cleanup(f, firstId, secondId);
        }
    }

    @Test
    @Transactional
    void oppositeDirectionTransferSubmissionsAcquireWarehouseLocksConsistently() throws Exception {
        Fixture f = fixture();
        jdbc.update(
                """
                UPDATE inventory_balances
                SET sellable_quantity=100, valuation_status='VALUED', carrying_value=1000
                WHERE mapping_id IN (?, ?)\
                """,
                b(f.destinationMapping),
                b(f.sourceMapping));
        List<TransferPair> transfers = new java.util.ArrayList<>();
        try {
            for (int attempt = 0; attempt < 10; attempt++) {
                var outbound =
                        service.create(
                                f.sourceManager,
                                new WarehouseTransferService.Create(
                                        UUID.randomUUID(),
                                        f.source,
                                        f.destination,
                                        List.of(
                                                new WarehouseTransferService.TransferLineRequest(
                                                        f.product, bd("4"))),
                                        "Concurrent outbound " + attempt));
                var inbound =
                        service.create(
                                f.sourceManager,
                                new WarehouseTransferService.Create(
                                        UUID.randomUUID(),
                                        f.destination,
                                        f.source,
                                        List.of(
                                                new WarehouseTransferService.TransferLineRequest(
                                                        f.product, bd("4"))),
                                        "Concurrent inbound " + attempt));
                transfers.add(
                        new TransferPair(
                                outbound.id(),
                                outbound.version(),
                                inbound.id(),
                                inbound.version(),
                                attempt));
            }
            org.springframework.test.context.transaction.TestTransaction.flagForCommit();
            org.springframework.test.context.transaction.TestTransaction.end();
            for (TransferPair pair : transfers) {
                CyclicBarrier barrier = new CyclicBarrier(2);
                try (var pool = Executors.newFixedThreadPool(2)) {
                    var a =
                            pool.submit(
                                    () ->
                                            submitAtBarrier(
                                                    barrier,
                                                    f.sourceManager,
                                                    pair.outboundId(),
                                                    pair.outboundVersion()));
                    var b =
                            pool.submit(
                                    () ->
                                            submitAtBarrier(
                                                    barrier,
                                                    f.destinationManager,
                                                    pair.inboundId(),
                                                    pair.inboundVersion()));
                    assertThat(List.of(a.get(45, TimeUnit.SECONDS), b.get(45, TimeUnit.SECONDS)))
                            .as(
                                    "opposite-direction transfer submissions on attempt %s",
                                    pair.attempt())
                            .containsExactly("SUBMITTED", "SUBMITTED");
                }
            }
        } finally {
            if (org.springframework.test.context.transaction.TestTransaction.isActive()) {
                org.springframework.test.context.transaction.TestTransaction.flagForRollback();
                org.springframework.test.context.transaction.TestTransaction.end();
            }
            cleanup(
                    f,
                    transfers.stream()
                            .flatMap(
                                    pair ->
                                            java.util.stream.Stream.of(
                                                    pair.outboundId(), pair.inboundId()))
                            .toArray(UUID[]::new));
            cleanup(f);
        }
    }

    @Test
    void failedMultiLineDispatchRollsBackEarlierStockAndLedgerWrites() {
        Fixture f = fixture();
        UUID product2 = UUID.randomUUID(),
                draftId = null,
                sourceMapping2 = null,
                destinationMapping2 = null;
        String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        try {
            jdbc.update(
                    """
                    INSERT INTO products(id, sku, product_name, category_id, base_unit_code,
                        lifecycle_status) VALUES(?, ?, ?, ?,'KG','ACTIVE')\
                    """,
                    b(product2),
                    "WTR-" + suffix,
                    "Rollback product " + suffix,
                    b(f.category));
            var source =
                    mappings.create(
                            f.sourceManager,
                            new ProductWarehouseMappingService.CreateMapping(
                                    product2, f.source, "Rollback source"));
            source =
                    mappings.enable(
                            f.sourceManager,
                            source.id(),
                            new ProductWarehouseMappingService.VersionedReason(
                                    source.version(), "Enable rollback source"));
            var destination =
                    mappings.create(
                            f.sourceManager,
                            new ProductWarehouseMappingService.CreateMapping(
                                    product2, f.destination, "Rollback destination"));
            destination =
                    mappings.enable(
                            f.sourceManager,
                            destination.id(),
                            new ProductWarehouseMappingService.VersionedReason(
                                    destination.version(), "Enable rollback destination"));
            sourceMapping2 = source.id();
            destinationMapping2 = destination.id();
            jdbc.update(
                    """
                    UPDATE inventory_balances
                    SET sellable_quantity=10, valuation_status='VALUED', carrying_value=100
                    WHERE mapping_id=?\
                    """,
                    b(source.id()));
            var draft =
                    service.create(
                            f.sourceManager,
                            new WarehouseTransferService.Create(
                                    UUID.randomUUID(),
                                    f.source,
                                    f.destination,
                                    List.of(
                                            new WarehouseTransferService.TransferLineRequest(
                                                    f.product, bd("4")),
                                            new WarehouseTransferService.TransferLineRequest(
                                                    product2, bd("4"))),
                                    "Atomic dispatch fixture"));
            draftId = draft.id();
            var pending =
                    service.submit(
                            f.sourceManager,
                            draft.id(),
                            new WarehouseTransferService.VersionReason(
                                    draft.version(), "Reserve both products"));
            var approved =
                    service.decide(
                            f.admin,
                            draft.id(),
                            new WarehouseTransferService.Decision(
                                    "APPROVED", pending.version(), "Independent approval"));
            var first = approved.lines().get(0);
            var second = approved.lines().get(1);
            UUID key = UUID.randomUUID();
            assertThatThrownBy(
                            () ->
                                    service.dispatch(
                                            f.sourceManager,
                                            approved.id(),
                                            new WarehouseTransferService.Post(
                                                    key,
                                                    List.of(
                                                            new WarehouseTransferService.PostLine(
                                                                    first.id(), bd("2")),
                                                            new WarehouseTransferService.PostLine(
                                                                    second.id(), bd("5"))),
                                                    "Second line exceeds reservation")))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM warehouse_transfer_dispatches WHERE"
                                            + " transfer_id=?",
                                    Integer.class,
                                    b(draft.id())))
                    .isZero();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT sellable_quantity FROM inventory_balances WHERE"
                                            + " mapping_id=?",
                                    BigDecimal.class,
                                    b(f.sourceMapping)))
                    .isEqualByComparingTo("10");
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT sellable_quantity FROM inventory_balances WHERE"
                                            + " mapping_id=?",
                                    BigDecimal.class,
                                    b(source.id())))
                    .isEqualByComparingTo("10");
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM stock_movements WHERE mapping_id IN (?,?)"
                                            + " AND movement_type='ISSUE'",
                                    Integer.class,
                                    b(f.sourceMapping),
                                    b(source.id())))
                    .isZero();
        } finally {
            cleanup(
                    f,
                    Arrays.asList(draftId),
                    Arrays.asList(sourceMapping2, destinationMapping2),
                    Arrays.asList(product2));
        }
    }

    private String submitAtBarrier(CyclicBarrier barrier, Jwt p, UUID id, long version) {
        try {
            barrier.await(15, TimeUnit.SECONDS);
            service.submit(
                    p,
                    id,
                    new WarehouseTransferService.VersionReason(version, "Concurrent reservation"));
            return "SUBMITTED";
        } catch (org.springframework.web.server.ResponseStatusException expected) {
            return "CONFLICT";
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void cleanup(Fixture f, UUID... transferIds) {
        cleanup(f, Arrays.asList(transferIds), List.of(), List.of());
    }

    private void cleanup(
            Fixture f, List<UUID> transferIds, List<UUID> extraMappings, List<UUID> extraProducts) {
        for (UUID id : transferIds)
            if (id != null) {
                jdbc.update(
                        "DELETE FROM warehouse_transfer_reservations WHERE transfer_id=?", b(id));
                jdbc.update("DELETE FROM warehouse_transfer_lines WHERE transfer_id=?", b(id));
                jdbc.update("DELETE FROM warehouse_transfers WHERE id=?", b(id));
                jdbc.update("DELETE FROM business_audit_events WHERE resource_id=?", b(id));
            }
        var actors =
                List.of(
                        UUID.fromString(f.sourceManager.getSubject()),
                        UUID.fromString(f.sourceManager2.getSubject()),
                        UUID.fromString(f.sourceOnlyManager.getSubject()),
                        UUID.fromString(f.destinationManager.getSubject()),
                        UUID.fromString(f.admin.getSubject()),
                        UUID.fromString(f.unrelated.getSubject()));
        for (UUID actor : actors)
            jdbc.update("DELETE FROM business_audit_events WHERE actor_employee_id=?", b(actor));
        jdbc.update(
                "DELETE FROM inventory_balances WHERE mapping_id IN (?,?)",
                b(f.sourceMapping),
                b(f.destinationMapping));
        jdbc.update(
                "DELETE FROM product_warehouse_mappings WHERE id IN (?,?)",
                b(f.sourceMapping),
                b(f.destinationMapping));
        for (UUID id : extraMappings)
            if (id != null) {
                jdbc.update("DELETE FROM inventory_balances WHERE mapping_id=?", b(id));
                jdbc.update("DELETE FROM product_warehouse_mappings WHERE id=?", b(id));
            }
        jdbc.update("DELETE FROM products WHERE id=?", b(f.product));
        for (UUID id : extraProducts)
            if (id != null) jdbc.update("DELETE FROM products WHERE id=?", b(id));
        jdbc.update("DELETE FROM categories WHERE id=?", b(f.category));
        for (UUID actor : actors) {
            jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id=?", b(actor));
            jdbc.update("DELETE FROM authentication_sessions WHERE employee_id=?", b(actor));
            jdbc.update("DELETE FROM employee_warehouse_assignments WHERE employee_id=?", b(actor));
            jdbc.update("DELETE FROM employees WHERE id=?", b(actor));
        }
        jdbc.update(
                "DELETE FROM warehouses WHERE id IN (?,?,?)",
                b(f.source),
                b(f.destination),
                b(f.unrelatedWarehouse));
    }

    @Test
    @Transactional
    void adjustmentsNeedIndependentApprovalProtectReservationsAndPreserveReclassificationValue() {
        Fixture f = fixture();
        var transfer =
                service.create(
                        f.sourceManager,
                        new WarehouseTransferService.Create(
                                UUID.randomUUID(),
                                f.source,
                                f.destination,
                                List.of(
                                        new WarehouseTransferService.TransferLineRequest(
                                                f.product, bd("4"))),
                                "Reserve before adjustment"));
        var reserved =
                service.submit(
                        f.sourceManager,
                        transfer.id(),
                        new WarehouseTransferService.VersionReason(
                                transfer.version(), "Reserve inventory"));
        assertThatThrownBy(
                        () ->
                                service.submitAdjustment(
                                        f.sourceManager,
                                        new WarehouseTransferService.AdjustmentRequest(
                                                UUID.randomUUID(),
                                                f.sourceMapping,
                                                f.source,
                                                0,
                                                bd("-7"),
                                                BigDecimal.ZERO,
                                                BigDecimal.ZERO,
                                                null,
                                                "Incorrect sellable count")))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);

        var adjustmentCommand =
                new WarehouseTransferService.AdjustmentRequest(
                        UUID.randomUUID(),
                        f.sourceMapping,
                        f.source,
                        0,
                        bd("-2"),
                        bd("2"),
                        BigDecimal.ZERO,
                        null,
                        "Reclassify damaged units");
        var move = service.submitAdjustment(f.sourceManager, adjustmentCommand);
        assertThat(service.submitAdjustment(f.sourceManager, adjustmentCommand).id())
                .isEqualTo(move.id());
        assertThatThrownBy(
                        () ->
                                service.decideAdjustment(
                                        f.sourceManager,
                                        move.id(),
                                        new WarehouseTransferService.Decision(
                                                "APPROVED", move.version(), "Self approval")))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        service.decideAdjustment(
                f.admin,
                move.id(),
                new WarehouseTransferService.Decision(
                        "APPROVED", move.version(), "Independent approval"));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT sellable_quantity FROM inventory_balances WHERE"
                                        + " mapping_id=?",
                                BigDecimal.class,
                                b(f.sourceMapping)))
                .isEqualByComparingTo("8");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT damaged_quantity FROM inventory_balances WHERE"
                                        + " mapping_id=?",
                                BigDecimal.class,
                                b(f.sourceMapping)))
                .isEqualByComparingTo("2");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT carrying_value FROM inventory_balances WHERE mapping_id=?",
                                BigDecimal.class,
                                b(f.sourceMapping)))
                .isEqualByComparingTo("100");
        assertThat(inventory.balances(f.sourceManager, f.source, 0, 50).content())
                .anySatisfy(
                        bal -> {
                            assertThat(bal.availableQuantity()).isEqualByComparingTo("4");
                        });
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM business_audit_events WHERE"
                                        + " resource_type='STOCK_ADJUSTMENT' AND resource_id=?",
                                Integer.class,
                                b(move.id())))
                .isEqualTo(2);
    }

    private Fixture fixture() {
        cleanInterruptedFixtures();
        String s = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        UUID source = warehouse("WT-S-" + s),
                destination = warehouse("WT-D-" + s),
                unrelatedWarehouse = warehouse("WT-XW-" + s);
        Jwt maker = principal("WT-M-" + s, List.of(source, destination), false),
                maker2 = principal("WT-M2-" + s, List.of(source), false),
                sourceOnly = principal("WT-SO-" + s, List.of(source), false),
                dest = principal("WT-R-" + s, List.of(destination), false),
                admin = principal("WT-A-" + s, List.of(), true),
                other = principal("WT-X-" + s, List.of(unrelatedWarehouse), false);
        UUID category = UUID.randomUUID(), product = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO categories(id,category_code,name,lifecycle_status)"
                        + " VALUES(?,?,?,'ACTIVE')",
                b(category),
                "WT-" + s,
                "Transfer category " + s);
        jdbc.update(
                """
                INSERT INTO products(id, sku, product_name, category_id, base_unit_code,
                    lifecycle_status) VALUES(?, ?, ?, ?,'KG','ACTIVE')\
                """,
                b(product),
                "WT-" + s,
                "Transfer item " + s,
                b(category));
        var sm =
                mappings.create(
                        maker,
                        new ProductWarehouseMappingService.CreateMapping(
                                product, source, "Transfer source"));
        sm =
                mappings.enable(
                        maker,
                        sm.id(),
                        new ProductWarehouseMappingService.VersionedReason(
                                sm.version(), "Enable source"));
        var dm =
                mappings.create(
                        maker,
                        new ProductWarehouseMappingService.CreateMapping(
                                product, destination, "Transfer destination"));
        dm =
                mappings.enable(
                        maker,
                        dm.id(),
                        new ProductWarehouseMappingService.VersionedReason(
                                dm.version(), "Enable destination"));
        jdbc.update(
                """
                UPDATE inventory_balances
                SET sellable_quantity=10, valuation_status='VALUED', carrying_value=100
                WHERE mapping_id=?\
                """,
                b(sm.id()));
        return new Fixture(
                maker,
                maker2,
                sourceOnly,
                dest,
                admin,
                other,
                source,
                destination,
                unrelatedWarehouse,
                category,
                product,
                sm.id(),
                dm.id());
    }

    private void cleanInterruptedFixtures() {
        List<byte[]> transfers =
                jdbc.query(
                        """
                        SELECT t.id
                        FROM warehouse_transfers t
                        JOIN warehouses s ON s.id=t.source_warehouse_id
                        JOIN warehouses d ON d.id=t.destination_warehouse_id
                        WHERE s.warehouse_code LIKE 'WT-S-%' OR d.warehouse_code LIKE 'WT-D-%'\
                        """,
                        (r, n) -> r.getBytes(1));
        for (byte[] transfer : transfers) {
            List<byte[]> dispatches =
                    jdbc.query(
                            "SELECT id FROM warehouse_transfer_dispatches WHERE transfer_id=?",
                            (r, n) -> r.getBytes(1),
                            transfer);
            for (byte[] dispatch : dispatches)
                jdbc.update(
                        "DELETE FROM warehouse_transfer_dispatch_lines WHERE dispatch_id=?",
                        dispatch);
            jdbc.update("DELETE FROM warehouse_transfer_dispatches WHERE transfer_id=?", transfer);
            List<byte[]> receipts =
                    jdbc.query(
                            "SELECT id FROM warehouse_transfer_receipts WHERE transfer_id=?",
                            (r, n) -> r.getBytes(1),
                            transfer);
            for (byte[] receipt : receipts)
                jdbc.update(
                        "DELETE FROM warehouse_transfer_receipt_lines WHERE receipt_id=?", receipt);
            jdbc.update("DELETE FROM warehouse_transfer_receipts WHERE transfer_id=?", transfer);
            jdbc.update(
                    "DELETE FROM warehouse_transfer_reservations WHERE transfer_id=?", transfer);
            jdbc.update("DELETE FROM warehouse_transfer_lines WHERE transfer_id=?", transfer);
            jdbc.update("DELETE FROM warehouse_transfers WHERE id=?", transfer);
        }
        List<byte[]> products =
                jdbc.query(
                        "SELECT id FROM products WHERE sku LIKE 'WT-%' OR sku LIKE 'WTR-%'",
                        (r, n) -> r.getBytes(1));
        for (byte[] product : products) {
            List<byte[]> mappingsForProduct =
                    jdbc.query(
                            "SELECT id FROM product_warehouse_mappings WHERE product_id=?",
                            (r, n) -> r.getBytes(1),
                            product);
            for (byte[] mapping : mappingsForProduct) {
                jdbc.update("DELETE FROM inventory_balances WHERE mapping_id=?", mapping);
                jdbc.update("DELETE FROM product_warehouse_mappings WHERE id=?", mapping);
            }
            jdbc.update("DELETE FROM products WHERE id=?", product);
        }
        jdbc.update("DELETE FROM categories WHERE category_code LIKE 'WT-%'");
        List<byte[]> employees =
                jdbc.query(
                        "SELECT id FROM employees WHERE employee_code LIKE 'WT-%'",
                        (r, n) -> r.getBytes(1));
        for (byte[] employee : employees) {
            jdbc.update("DELETE FROM business_audit_events WHERE actor_employee_id=?", employee);
            jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id=?", employee);
            jdbc.update("DELETE FROM authentication_sessions WHERE employee_id=?", employee);
            jdbc.update("DELETE FROM employee_warehouse_assignments WHERE employee_id=?", employee);
            jdbc.update("DELETE FROM employees WHERE id=?", employee);
        }
        jdbc.update(
                """
                DELETE
                FROM warehouses
                WHERE warehouse_code LIKE 'WT-S-%' OR warehouse_code LIKE 'WT-D-%' OR warehouse_code LIKE 'WT-XW-%'\
                """);
    }

    private UUID warehouse(String code) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                """
                INSERT INTO warehouses(id, warehouse_code, name, warehouse_type, address_line_1, city, state,
                    postal_code, lifecycle_status, ever_activated) VALUES(?, ?, ?,'BULK_STORAGE','1 Transfer Road','Pune','Maharashtra','411001','ACTIVE',
                    TRUE)\
                """,
                b(id),
                code,
                "Transfer " + code);
        return id;
    }

    private Jwt principal(String code, List<UUID> warehouses, boolean admin) {
        UUID employee = UUID.randomUUID(), session = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status)"
                        + " VALUES(?,?,?,?,'ACTIVE')",
                b(employee),
                code,
                employee + "@transfer.test",
                code);
        if (admin)
            jdbc.update(
                    "INSERT INTO employee_role_assignments(id,employee_id,role_code)"
                            + " VALUES(?,?,'SUPER_ADMIN')",
                    b(UUID.randomUUID()),
                    b(employee));
        for (UUID w : warehouses) {
            UUID assignment = UUID.randomUUID();
            jdbc.update(
                    "INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id)"
                            + " VALUES(?,?,?)",
                    b(assignment),
                    b(employee),
                    b(w));
            jdbc.update(
                    """
                    INSERT INTO employee_role_assignments(id, employee_id, role_code, warehouse_assignment_id,
                        warehouse_id) VALUES(?, ?,'INVENTORY_MANAGER', ?, ?)\
                    """,
                    b(UUID.randomUUID()),
                    b(employee),
                    b(assignment),
                    b(w));
        }
        jdbc.update(
                """
                INSERT INTO authentication_sessions(id, employee_id, authorization_version, absolute_expires_at,
                    last_reauthenticated_at) VALUES(?, ?,0, CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,
                    CURRENT_TIMESTAMP(6))\
                """,
                b(session),
                b(employee));
        return Jwt.withTokenValue("transfer-test")
                .header("alg", "RS256")
                .subject(employee.toString())
                .claim("sid", session.toString())
                .claim("authorization_version", 0L)
                .build();
    }

    private static byte[] b(UUID x) {
        return ByteBuffer.allocate(16)
                .putLong(x.getMostSignificantBits())
                .putLong(x.getLeastSignificantBits())
                .array();
    }

    private static BigDecimal bd(String x) {
        return new BigDecimal(x);
    }

    private record Fixture(
            Jwt sourceManager,
            Jwt sourceManager2,
            Jwt sourceOnlyManager,
            Jwt destinationManager,
            Jwt admin,
            Jwt unrelated,
            UUID source,
            UUID destination,
            UUID unrelatedWarehouse,
            UUID category,
            UUID product,
            UUID sourceMapping,
            UUID destinationMapping) {}

    private record TransferPair(
            UUID outboundId,
            long outboundVersion,
            UUID inboundId,
            long inboundVersion,
            int attempt) {}
}
