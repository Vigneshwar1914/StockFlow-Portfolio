package com.stockflow.inventory;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
class WarehouseTransferController {
    private final WarehouseTransferService service;

    WarehouseTransferController(WarehouseTransferService service) {
        this.service = service;
    }

    @GetMapping("/api/warehouse-transfers")
    WarehouseTransferService.Page transfers(
            @AuthenticationPrincipal Jwt p,
            @RequestParam UUID warehouseId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return service.list(p, warehouseId, status, page, size);
    }

    @PostMapping("/api/warehouse-transfers")
    ResponseEntity<WarehouseTransferService.Transfer> create(
            @AuthenticationPrincipal Jwt p, @Valid @RequestBody CreateTransfer r) {
        var x =
                service.create(
                        p,
                        new WarehouseTransferService.Create(
                                r.idempotencyKey(),
                                r.sourceWarehouseId(),
                                r.destinationWarehouseId(),
                                r.lines().stream()
                                        .map(
                                                l ->
                                                        new WarehouseTransferService
                                                                .TransferLineRequest(
                                                                l.productId(), l.quantity()))
                                        .toList(),
                                r.reason()));
        return ResponseEntity.created(URI.create("/api/warehouse-transfers/" + x.id())).body(x);
    }

    @GetMapping("/api/warehouse-transfers/{id}")
    WarehouseTransferService.Transfer get(@AuthenticationPrincipal Jwt p, @PathVariable UUID id) {
        return service.get(p, id);
    }

    @PostMapping("/api/warehouse-transfers/{id}/submission")
    WarehouseTransferService.Transfer submit(
            @AuthenticationPrincipal Jwt p,
            @PathVariable UUID id,
            @Valid @RequestBody VersionReason r) {
        return service.submit(
                p, id, new WarehouseTransferService.VersionReason(r.expectedVersion(), r.reason()));
    }

    @PostMapping("/api/warehouse-transfers/{id}/approval-decisions")
    WarehouseTransferService.Transfer decide(
            @AuthenticationPrincipal Jwt p, @PathVariable UUID id, @Valid @RequestBody Decision r) {
        return service.decide(
                p,
                id,
                new WarehouseTransferService.Decision(
                        r.outcome(), r.expectedVersion(), r.reason()));
    }

    @PostMapping("/api/warehouse-transfers/{id}/dispatches")
    WarehouseTransferService.Transfer dispatch(
            @AuthenticationPrincipal Jwt p,
            @PathVariable UUID id,
            @Valid @RequestBody TransferPost r) {
        return service.dispatch(
                p,
                id,
                new WarehouseTransferService.Post(
                        r.idempotencyKey(),
                        r.lines().stream()
                                .map(
                                        l ->
                                                new WarehouseTransferService.PostLine(
                                                        l.transferLineId(), l.quantity()))
                                .toList(),
                        r.reason()));
    }

    @PostMapping("/api/warehouse-transfers/{id}/receipts")
    WarehouseTransferService.Transfer receive(
            @AuthenticationPrincipal Jwt p,
            @PathVariable UUID id,
            @Valid @RequestBody TransferPost r) {
        return service.receive(
                p,
                id,
                new WarehouseTransferService.Post(
                        r.idempotencyKey(),
                        r.lines().stream()
                                .map(
                                        l ->
                                                new WarehouseTransferService.PostLine(
                                                        l.transferLineId(), l.quantity()))
                                .toList(),
                        r.reason()));
    }

    @PostMapping("/api/warehouse-transfers/{id}/cancellation")
    WarehouseTransferService.Transfer cancel(
            @AuthenticationPrincipal Jwt p,
            @PathVariable UUID id,
            @Valid @RequestBody VersionReason r) {
        return service.cancel(
                p, id, new WarehouseTransferService.VersionReason(r.expectedVersion(), r.reason()));
    }

    @GetMapping("/api/inventory/adjustments")
    WarehouseTransferService.AdjustmentPage adjustments(
            @AuthenticationPrincipal Jwt p,
            @RequestParam UUID warehouseId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return service.listAdjustments(p, warehouseId, status, page, size);
    }

    @PostMapping("/api/inventory/adjustments")
    ResponseEntity<WarehouseTransferService.Adjustment> submitAdjustment(
            @AuthenticationPrincipal Jwt p, @Valid @RequestBody AdjustmentRequest r) {
        var x =
                service.submitAdjustment(
                        p,
                        new WarehouseTransferService.AdjustmentRequest(
                                r.idempotencyKey(),
                                r.mappingId(),
                                r.warehouseId(),
                                r.expectedBalanceVersion(),
                                r.sellableDelta(),
                                r.damagedDelta(),
                                r.quarantinedDelta(),
                                r.unitCost(),
                                r.reason()));
        return ResponseEntity.created(URI.create("/api/inventory/adjustments/" + x.id())).body(x);
    }

    @GetMapping("/api/inventory/adjustments/{id}")
    WarehouseTransferService.Adjustment adjustment(
            @AuthenticationPrincipal Jwt p, @PathVariable UUID id) {
        return service.getAdjustment(p, id);
    }

    @PostMapping("/api/inventory/adjustments/{id}/approval-decisions")
    WarehouseTransferService.Adjustment decideAdjustment(
            @AuthenticationPrincipal Jwt p, @PathVariable UUID id, @Valid @RequestBody Decision r) {
        return service.decideAdjustment(
                p,
                id,
                new WarehouseTransferService.Decision(
                        r.outcome(), r.expectedVersion(), r.reason()));
    }

    record CreateTransfer(
            @NotNull UUID idempotencyKey,
            @NotNull UUID sourceWarehouseId,
            @NotNull UUID destinationWarehouseId,
            @NotNull @Size(min = 1, max = 100) List<@Valid TransferLineRequest> lines,
            @NotBlank @Size(max = 1000) String reason) {}

    record TransferLineRequest(
            @NotNull UUID productId,
            @NotNull @Positive @Digits(integer = 13, fraction = 6) BigDecimal quantity) {}

    record VersionReason(
            @NotNull @PositiveOrZero Long expectedVersion,
            @NotBlank @Size(max = 1000) String reason) {}

    record Decision(
            @NotBlank String outcome,
            @NotNull @PositiveOrZero Long expectedVersion,
            @NotBlank @Size(max = 1000) String reason) {}

    record TransferPost(
            @NotNull UUID idempotencyKey,
            @NotNull @Size(min = 1, max = 100) List<@Valid TransferPostLine> lines,
            @NotBlank @Size(max = 1000) String reason) {}

    record TransferPostLine(
            @NotNull UUID transferLineId,
            @NotNull @Positive @Digits(integer = 13, fraction = 6) BigDecimal quantity) {}

    record AdjustmentRequest(
            @NotNull UUID idempotencyKey,
            @NotNull UUID mappingId,
            @NotNull UUID warehouseId,
            @NotNull @PositiveOrZero Long expectedBalanceVersion,
            @NotNull @Digits(integer = 13, fraction = 6) BigDecimal sellableDelta,
            @NotNull @Digits(integer = 13, fraction = 6) BigDecimal damagedDelta,
            @NotNull @Digits(integer = 13, fraction = 6) BigDecimal quarantinedDelta,
            @DecimalMin("0.0") @Digits(integer = 13, fraction = 6) BigDecimal unitCost,
            @NotBlank @Size(max = 1000) String reason) {}
}
