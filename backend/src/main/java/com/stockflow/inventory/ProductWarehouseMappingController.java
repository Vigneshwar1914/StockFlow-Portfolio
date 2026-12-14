package com.stockflow.inventory;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/product-warehouse-mappings")
class ProductWarehouseMappingController {
    private final ProductWarehouseMappingService mappings;

    ProductWarehouseMappingController(ProductWarehouseMappingService mappings) { this.mappings = mappings; }

    @PostMapping
    ResponseEntity<ProductWarehouseMappingService.MappingResponse> create(@AuthenticationPrincipal Jwt actor,
            @Valid @RequestBody CreateRequest request) {
        var mapping = mappings.create(actor, new ProductWarehouseMappingService.CreateMapping(
                request.productId(), request.warehouseId(), request.reason()));
        return ResponseEntity.created(URI.create("/api/product-warehouse-mappings/" + mapping.id())).body(mapping);
    }

    @GetMapping
    ProductWarehouseMappingService.MappingPage search(@AuthenticationPrincipal Jwt actor,
            @RequestParam(required = false) UUID warehouseId, @RequestParam(required = false) UUID productId,
            @RequestParam(required = false) String lifecycleStatus, @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return mappings.search(actor, warehouseId, productId, lifecycleStatus, search, page, size);
    }

    @GetMapping("/{id}")
    ProductWarehouseMappingService.MappingResponse get(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id) {
        return mappings.get(actor, id);
    }

    @PostMapping("/{id}/enable")
    ProductWarehouseMappingService.MappingResponse enable(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody LifecycleRequest request) {
        return mappings.enable(actor, id, request.command());
    }

    @PostMapping("/{id}/restrict")
    ProductWarehouseMappingService.MappingResponse restrict(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody LifecycleRequest request) {
        return mappings.restrict(actor, id, request.command());
    }

    @PostMapping("/{id}/disable")
    ProductWarehouseMappingService.MappingResponse disable(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody LifecycleRequest request) {
        return mappings.disable(actor, id, request.command());
    }

    @PostMapping("/{id}/reopen-for-correction")
    ProductWarehouseMappingService.MappingResponse reopenForCorrection(@AuthenticationPrincipal Jwt actor,
            @PathVariable UUID id, @Valid @RequestBody LifecycleRequest request) {
        return mappings.reopenForCorrection(actor, id, request.command());
    }

    @PutMapping("/{id}/thresholds")
    ProductWarehouseMappingService.MappingResponse thresholds(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody ThresholdRequest request) {
        return mappings.updateThresholds(actor, id, new ProductWarehouseMappingService.ThresholdCommand(
                request.lowStockThreshold(), request.reorderThreshold(), request.expectedVersion(), request.reason()));
    }

    @GetMapping("/{id}/eligibility")
    ProductWarehouseMappingService.EligibilityResponse eligibility(@AuthenticationPrincipal Jwt actor,
            @PathVariable UUID id, @RequestParam String operation) {
        return mappings.evaluate(actor, id, operation);
    }

    record CreateRequest(@NotNull UUID productId, @NotNull UUID warehouseId, @NotBlank @Size(max = 1000) String reason) { }
    record LifecycleRequest(@NotNull @PositiveOrZero Long expectedVersion,
                            @NotBlank @Size(max = 1000) String reason) {
        ProductWarehouseMappingService.VersionedReason command() {
            return new ProductWarehouseMappingService.VersionedReason(expectedVersion, reason);
        }
    }
    record ThresholdRequest(String lowStockThreshold, String reorderThreshold,
                            @NotNull @PositiveOrZero Long expectedVersion,
                            @NotBlank @Size(max = 1000) String reason) { }
}
