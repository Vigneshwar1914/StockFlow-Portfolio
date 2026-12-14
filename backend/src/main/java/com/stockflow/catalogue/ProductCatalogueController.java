package com.stockflow.catalogue;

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
@RequestMapping("/api/products")
class ProductCatalogueController {
    private final ProductCatalogueService products;

    ProductCatalogueController(ProductCatalogueService products) { this.products = products; }

    @PostMapping
    ResponseEntity<ProductCatalogueService.ProductResponse> create(@AuthenticationPrincipal Jwt actor,
            @Valid @RequestBody CreateProductRequest request) {
        var product = products.create(actor, new ProductCatalogueService.CreateProduct(request.sku(), request.name(),
                request.categoryId(), request.baseUnitCode(), request.description(), request.brand(),
                request.manufacturer(), request.modelNumber()));
        return ResponseEntity.created(URI.create("/api/products/" + product.id())).body(product);
    }

    @GetMapping
    ProductCatalogueService.ProductPage list(@AuthenticationPrincipal Jwt actor,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) String baseUnitCode,
            @RequestParam(required = false) ProductStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return products.list(actor, new ProductCatalogueService.ProductFilter(search, categoryId, baseUnitCode, status, page, size));
    }

    @GetMapping("/{id}")
    ProductCatalogueService.ProductResponse get(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id) {
        return products.get(actor, id);
    }

    @PutMapping("/{id}")
    ProductCatalogueService.ProductResponse update(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody UpdateProductRequest request) {
        return products.update(actor, id, new ProductCatalogueService.UpdateProduct(request.name(), request.categoryId(),
                request.baseUnitCode(), request.description(), request.brand(), request.manufacturer(),
                request.modelNumber(), request.expectedVersion(), request.reason()));
    }

    @PostMapping("/{id}/activation")
    ProductCatalogueService.ProductResponse activate(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody VersionRequest request) {
        return products.activate(actor, id, new ProductCatalogueService.LifecycleCommand(request.expectedVersion(), null));
    }

    @PostMapping("/{id}/deactivation")
    ProductCatalogueService.ProductResponse deactivate(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody LifecycleRequest request) {
        return products.deactivate(actor, id, new ProductCatalogueService.LifecycleCommand(request.expectedVersion(), request.reason()));
    }

    @PostMapping("/{id}/archive")
    ProductCatalogueService.ProductResponse archive(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody LifecycleRequest request) {
        return products.archive(actor, id, new ProductCatalogueService.LifecycleCommand(request.expectedVersion(), request.reason()));
    }

    @PostMapping("/{id}/restoration")
    ProductCatalogueService.ProductResponse restore(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody LifecycleRequest request) {
        return products.restore(actor, id, new ProductCatalogueService.LifecycleCommand(request.expectedVersion(), request.reason()));
    }

    record CreateProductRequest(@Size(max = 100) String sku,
                                @NotBlank @Size(max = 200) String name,
                                UUID categoryId,
                                @Size(max = 10) String baseUnitCode,
                                @Size(max = 2000) String description,
                                @Size(max = 120) String brand,
                                @Size(max = 120) String manufacturer,
                                @Size(max = 120) String modelNumber) { }

    record UpdateProductRequest(@NotBlank @Size(max = 200) String name,
                                UUID categoryId,
                                @Size(max = 10) String baseUnitCode,
                                @Size(max = 2000) String description,
                                @Size(max = 120) String brand,
                                @Size(max = 120) String manufacturer,
                                @Size(max = 120) String modelNumber,
                                @NotNull @PositiveOrZero Long expectedVersion,
                                @Size(max = 2000) String reason) { }

    record VersionRequest(@NotNull @PositiveOrZero Long expectedVersion) { }
    record LifecycleRequest(@NotNull @PositiveOrZero Long expectedVersion,
                            @NotBlank @Size(max = 2000) String reason) { }
}
