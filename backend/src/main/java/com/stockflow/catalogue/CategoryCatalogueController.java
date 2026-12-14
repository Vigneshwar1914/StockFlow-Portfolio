package com.stockflow.catalogue;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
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
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/categories")
class CategoryCatalogueController {
    private final CategoryCatalogueService categories;

    CategoryCatalogueController(CategoryCatalogueService categories) { this.categories = categories; }

    @PostMapping
    ResponseEntity<CategoryCatalogueService.CategoryResponse> create(@AuthenticationPrincipal Jwt actor,
            @Valid @RequestBody CreateCategoryRequest request) {
        var category = categories.create(actor, new CategoryCatalogueService.CreateCategory(
                request.code(), request.name(), request.description(), request.parentId()));
        return ResponseEntity.created(URI.create("/api/categories/" + category.id())).body(category);
    }

    @GetMapping
    CategoryCatalogueService.CategoryPage list(@AuthenticationPrincipal Jwt actor,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) CategoryStatus status,
            @RequestParam(required = false) UUID parentId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return categories.list(actor, new CategoryCatalogueService.CategoryFilter(search, status, parentId, page, size));
    }

    @GetMapping("/tree")
    List<CategoryCatalogueService.CategoryTreeNode> tree(@AuthenticationPrincipal Jwt actor) {
        return categories.tree(actor);
    }

    @GetMapping("/{id}")
    CategoryCatalogueService.CategoryResponse get(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id) {
        return categories.get(actor, id);
    }

    @PutMapping("/{id}")
    CategoryCatalogueService.CategoryResponse update(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody UpdateCategoryRequest request) {
        return categories.update(actor, id, new CategoryCatalogueService.UpdateCategory(
                request.name(), request.description(), request.expectedVersion()));
    }

    @PutMapping("/{id}/parent")
    CategoryCatalogueService.CategoryResponse reparent(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody ReparentCategoryRequest request) {
        return categories.reparent(actor, id, new CategoryCatalogueService.ReparentCategory(
                request.parentId(), request.reason(), request.expectedVersion()));
    }

    @PostMapping("/{id}/deactivation")
    CategoryCatalogueService.CategoryResponse deactivate(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody LifecycleRequest request) {
        return categories.deactivate(actor, id, new CategoryCatalogueService.LifecycleCommand(request.expectedVersion(), request.reason()));
    }

    @PostMapping("/{id}/reactivation")
    CategoryCatalogueService.CategoryResponse reactivate(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody LifecycleRequest request) {
        return categories.reactivate(actor, id, new CategoryCatalogueService.LifecycleCommand(request.expectedVersion(), request.reason()));
    }

    @PostMapping("/{id}/archive")
    CategoryCatalogueService.CategoryResponse archive(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody LifecycleRequest request) {
        return categories.archive(actor, id, new CategoryCatalogueService.LifecycleCommand(request.expectedVersion(), request.reason()));
    }

    @PostMapping("/{id}/restoration")
    CategoryCatalogueService.CategoryResponse restore(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody LifecycleRequest request) {
        return categories.restore(actor, id, new CategoryCatalogueService.LifecycleCommand(request.expectedVersion(), request.reason()));
    }

    record CreateCategoryRequest(@NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,50}") String code,
                                 @NotBlank @Size(max = 120) String name,
                                 @Size(max = 1000) String description,
                                 UUID parentId) { }

    record UpdateCategoryRequest(@NotBlank @Size(max = 120) String name,
                                 @Size(max = 1000) String description,
                                 @NotNull @PositiveOrZero Long expectedVersion) { }

    record ReparentCategoryRequest(UUID parentId, @NotBlank String reason,
                                   @NotNull @PositiveOrZero Long expectedVersion) { }

    record LifecycleRequest(@NotNull @PositiveOrZero Long expectedVersion, @NotBlank String reason) { }
}
