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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/inventory")
class InventoryController {
    private final OpeningStockService openingStock;
    private final InventoryQueryService queries;
    InventoryController(OpeningStockService openingStock,InventoryQueryService queries){this.openingStock=openingStock;this.queries=queries;}

    @GetMapping("/balances")
    InventoryQueryService.BalancePage balances(@AuthenticationPrincipal Jwt p,@RequestParam(required=false) UUID warehouseId,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="25") int size){return queries.balances(p,warehouseId,page,size);}

    @GetMapping("/movements")
    InventoryQueryService.MovementPage movements(@AuthenticationPrincipal Jwt p,@RequestParam UUID warehouseId,
            @RequestParam(required=false) UUID mappingId,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="25") int size){return queries.movements(p,warehouseId,mappingId,page,size);}

    @PostMapping("/opening-stock")
    ResponseEntity<OpeningStockService.EntryResponse> request(@AuthenticationPrincipal Jwt p,@Valid @RequestBody OpeningStockRequest r){
        var created=openingStock.request(p,r.command());return ResponseEntity.created(URI.create("/api/inventory/opening-stock/"+created.id())).body(created);
    }
    @GetMapping("/opening-stock")
    OpeningStockService.Page openingStock(@AuthenticationPrincipal Jwt p,@RequestParam(required=false) UUID warehouseId,
            @RequestParam(required=false) String status,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="25") int size){return openingStock.list(p,warehouseId,status,page,size);}
    @GetMapping("/opening-stock/{id}")
    OpeningStockService.EntryResponse openingStock(@AuthenticationPrincipal Jwt p,@PathVariable UUID id){return openingStock.get(p,id);}
    @PostMapping("/opening-stock/{id}/approval-decisions")
    OpeningStockService.EntryResponse decide(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody DecisionRequest r){
        return openingStock.decide(p,id,new OpeningStockService.Decision(r.outcome(),r.expectedVersion(),r.reason()));
    }

    record OpeningStockRequest(@NotNull UUID mappingId,@NotNull UUID warehouseId,@NotNull @Positive @Digits(integer=13,fraction=6) BigDecimal quantity,
            @NotNull @DecimalMin("0.0") @Digits(integer=13,fraction=6) BigDecimal unitCost,@NotNull @PositiveOrZero Long expectedBalanceVersion,
            @NotNull UUID idempotencyKey,@NotBlank @Size(max=1000) String reason){
        OpeningStockService.Request command(){return new OpeningStockService.Request(mappingId,warehouseId,quantity,unitCost,expectedBalanceVersion,idempotencyKey,reason);}
    }
    record DecisionRequest(@NotBlank String outcome,@NotNull @PositiveOrZero Long expectedVersion,@NotBlank @Size(max=1000) String reason) { }
}
