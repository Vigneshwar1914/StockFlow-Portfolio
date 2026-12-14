package com.stockflow.procurement;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
class ProcurementController {
    private final PurchaseOrderService procurement;
    ProcurementController(PurchaseOrderService procurement) { this.procurement=procurement; }

    @PostMapping("/purchase-orders")
    ResponseEntity<PurchaseOrderService.PurchaseOrderResponse> create(@AuthenticationPrincipal Jwt actor,@Valid @RequestBody CreateOrder body) {
        var result=procurement.create(actor,new PurchaseOrderService.CreateCommand(body.supplierId(),body.warehouseId(),body.expectedDeliveryDate(),body.idempotencyKey(),body.reason(),
                body.lines().stream().map(x->new PurchaseOrderService.LineCommand(x.supplierOfferId(),x.quantity(),x.discountPercent())).toList()));
        return ResponseEntity.created(URI.create("/api/purchase-orders/"+result.id())).body(result);
    }
    @GetMapping("/purchase-orders")
    PurchaseOrderService.PurchaseOrderPage orders(@AuthenticationPrincipal Jwt actor,@RequestParam(required=false) UUID warehouseId,@RequestParam(required=false) UUID supplierId,
                                                   @RequestParam(required=false) String status,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="25") int size) {
        return procurement.list(actor,warehouseId,supplierId,status,page,size);
    }
    @GetMapping("/purchase-orders/{id}") PurchaseOrderService.PurchaseOrderResponse order(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id) { return procurement.get(actor,id); }
    @PostMapping("/purchase-orders/{id}/submit") PurchaseOrderService.PurchaseOrderResponse submit(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody Action body) {
        return procurement.submit(actor,id,new PurchaseOrderService.VersionedAction(body.expectedVersion(),body.reason()));
    }
    @PostMapping("/purchase-orders/{id}/decision") PurchaseOrderService.PurchaseOrderResponse decide(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody Decision body) {
        return procurement.decide(actor,id,new PurchaseOrderService.Decision(body.outcome(),body.expectedVersion(),body.reason()));
    }
    @PostMapping("/purchase-orders/{id}/cancel") PurchaseOrderService.PurchaseOrderResponse cancel(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody Action body) {
        return procurement.cancel(actor,id,new PurchaseOrderService.VersionedAction(body.expectedVersion(),body.reason()));
    }
    @PostMapping("/goods-receipts")
    ResponseEntity<PurchaseOrderService.GoodsReceiptResponse> receive(@AuthenticationPrincipal Jwt actor,@Valid @RequestBody Receipt body) {
        var result=procurement.receive(actor,new PurchaseOrderService.ReceiptCommand(body.purchaseOrderId(),body.expectedOrderVersion(),body.idempotencyKey(),body.reason(),
                body.lines().stream().map(x->new PurchaseOrderService.ReceiptLineCommand(x.purchaseOrderLineId(),x.deliveredQuantity(),x.acceptedQuantity(),x.damagedQuantity(),x.rejectedQuantity())).toList()));
        return ResponseEntity.created(URI.create("/api/goods-receipts/"+result.id())).body(result);
    }
    @GetMapping("/goods-receipts") PurchaseOrderService.ReceiptPage receipts(@AuthenticationPrincipal Jwt actor,@RequestParam(required=false) UUID warehouseId,
            @RequestParam(required=false) UUID purchaseOrderId,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="25") int size) {
        return procurement.listReceipts(actor,warehouseId,purchaseOrderId,page,size);
    }
    @GetMapping("/goods-receipts/{id}") PurchaseOrderService.GoodsReceiptResponse receipt(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id) { return procurement.getReceipt(actor,id); }

    record CreateOrder(@NotNull UUID supplierId,@NotNull UUID warehouseId,@NotNull LocalDate expectedDeliveryDate,@NotNull UUID idempotencyKey,
                       @NotBlank @Size(max=1000) String reason,@NotNull @Size(min=1,max=50) List<@Valid OrderLine> lines) { }
    record OrderLine(@NotNull UUID supplierOfferId,@NotNull @Positive @Digits(integer=13,fraction=6) BigDecimal quantity,
                     @NotNull @PositiveOrZero @DecimalMax("100.0000") @Digits(integer=3,fraction=4) BigDecimal discountPercent) { }
    record Action(@PositiveOrZero long expectedVersion,@NotBlank @Size(max=1000) String reason) { }
    record Decision(@NotBlank String outcome,@PositiveOrZero long expectedVersion,@NotBlank @Size(max=1000) String reason) { }
    record Receipt(@NotNull UUID purchaseOrderId,@PositiveOrZero long expectedOrderVersion,@NotNull UUID idempotencyKey,@NotBlank @Size(max=1000) String reason,
                   @NotNull @Size(min=1,max=50) List<@Valid ReceiptLine> lines) { }
    record ReceiptLine(@NotNull UUID purchaseOrderLineId,@NotNull @Positive @Digits(integer=13,fraction=6) BigDecimal deliveredQuantity,
                       @NotNull @PositiveOrZero @Digits(integer=13,fraction=6) BigDecimal acceptedQuantity,
                       @NotNull @PositiveOrZero @Digits(integer=13,fraction=6) BigDecimal damagedQuantity,
                       @NotNull @PositiveOrZero @Digits(integer=13,fraction=6) BigDecimal rejectedQuantity) { }
}
