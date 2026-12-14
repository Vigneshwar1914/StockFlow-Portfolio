package com.stockflow.catalogue;

import com.stockflow.supplier.SupplierOfferDependencyService;
import com.stockflow.inventory.ProductWarehouseMappingService;
import com.stockflow.employee.AuthorizationService;
import com.stockflow.platform.audit.BusinessAuditService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class ProductCatalogueService {
    private final ProductRepository products;
    private final ProductCatalogueStore catalogue;
    private final ProductSkuAllocator skuAllocator;
    private final ProductOperationalDependencyStore operationalDependencies;
    private final CategoryHierarchyStore hierarchy;
    private final CategoryRepository categories;
    private final UnitOfMeasureRepository units;
    private final AuthorizationService authorization;
    private final BusinessAuditService audit;
    private final SupplierOfferDependencyService offerDependencies;
    private final ProductWarehouseMappingService warehouseMappings;

    ProductCatalogueService(ProductRepository products, ProductCatalogueStore catalogue,
                            ProductSkuAllocator skuAllocator, ProductOperationalDependencyStore operationalDependencies,
                            CategoryHierarchyStore hierarchy,
                            CategoryRepository categories, UnitOfMeasureRepository units,
                            AuthorizationService authorization, BusinessAuditService audit,
                            SupplierOfferDependencyService offerDependencies,
                            ProductWarehouseMappingService warehouseMappings) {
        this.products = products;
        this.catalogue = catalogue;
        this.skuAllocator = skuAllocator;
        this.operationalDependencies = operationalDependencies;
        this.hierarchy = hierarchy;
        this.categories = categories;
        this.units = units;
        this.authorization = authorization;
        this.audit = audit;
        this.offerDependencies = offerDependencies;
        this.warehouseMappings = warehouseMappings;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProductResponse create(Jwt principal, CreateProduct input) {
        UUID actor = requireManager(principal);
        if (input == null) throw new IllegalArgumentException("Product fields are required.");
        String name = requiredText(input.name(), 200, "Product name");
        String description = optionalText(input.description(), 2000, "Product description");
        String brand = optionalText(input.brand(), 120, "Brand");
        String manufacturer = optionalText(input.manufacturer(), 120, "Manufacturer");
        String modelNumber = optionalText(input.modelNumber(), 120, "Model number");
        String unitCode = input.baseUnitCode() == null ? null : canonicalUnit(input.baseUnitCode());

        hierarchy.lockForMutation();
        List<Category> categoryRows = categories.findAll(org.springframework.data.domain.Sort.by("id"));
        Category category = input.categoryId() == null ? null : findCategory(input.categoryId(), categoryRows);
        ensureNotArchived(category);
        if (unitCode != null) requireUnit(unitCode);

        boolean automatic = input.sku() == null;
        String sku = automatic ? nextUnusedSku() : Product.canonicalSku(input.sku());
        if (!automatic && products.existsBySku(sku)) throw conflict("Product SKU is already in use.");
        Product product = Product.create(sku, name, input.categoryId(), unitCode, description, brand, manufacturer, modelNumber);
        try {
            product = products.saveAndFlush(product);
        } catch (DataIntegrityViolationException collision) {
            throw conflict("Product SKU or master-data reference conflicts with an existing record.");
        }
        audit.recordProductChange(actor, context(principal), product.id(), "CREATED", null, values(product), null);
        return response(product);
    }

    public ProductResponse get(Jwt principal, UUID id) {
        authorization.requireActiveEmployee(principal);
        return response(find(id));
    }

    public ProductPage list(Jwt principal, ProductFilter filter) {
        authorization.requireActiveEmployee(principal);
        if (filter == null) filter = new ProductFilter(null, null, null, null, 0, 25);
        validatePage(filter.page(), filter.size());
        if (filter.search() != null && filter.search().length() > 200) {
            throw new IllegalArgumentException("Product search is too long.");
        }
        return catalogue.list(filter);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProductResponse update(Jwt principal, UUID id, UpdateProduct input) {
        UUID actor = requireManager(principal);
        if (input == null) throw new IllegalArgumentException("Product fields are required.");
        String name = requiredText(input.name(), 200, "Product name");
        String description = optionalText(input.description(), 2000, "Product description");
        String brand = optionalText(input.brand(), 120, "Brand");
        String manufacturer = optionalText(input.manufacturer(), 120, "Manufacturer");
        String modelNumber = optionalText(input.modelNumber(), 120, "Model number");
        String unitCode = input.baseUnitCode() == null ? null : canonicalUnit(input.baseUnitCode());
        String reason = optionalReason(input.reason());

        hierarchy.lockForMutation();
        List<Category> categoryRows = categories.findAll(org.springframework.data.domain.Sort.by("id"));
        Product product = lockProduct(id);
        ensureWritable(product);
        requireVersion(product, input.expectedVersion());
        Category category = input.categoryId() == null ? null : findCategory(input.categoryId(), categoryRows);
        ensureNotArchived(category);
        if (unitCode != null) requireUnit(unitCode);
        boolean categoryChanged = !java.util.Objects.equals(product.categoryId(), input.categoryId());
        boolean unitChanged = !java.util.Objects.equals(product.baseUnitCode(), unitCode);
        if (unitChanged && (catalogue.hasConversionDefinitions(product.id()) || operationalDependencies.hasOperationalReferences(product.id())
                || offerDependencies.hasProductOfferHistory(product.id()))) {
            throw conflict("Base unit cannot change after conversion definitions, supplier offer history or operational references exist.");
        }
        Map<String, Object> before = values(product);
        product.update(name, input.categoryId(), unitCode, description, brand, manufacturer, modelNumber);
        if (product.status() == ProductStatus.ACTIVE) validateActivationRequirements(product, categoryRows);
        save(product);
        Map<String, Object> after = values(product);
        audit.recordProductChange(actor, context(principal), product.id(), "UPDATED", before, after, reason);
        if (categoryChanged) audit.recordProductChange(actor, context(principal), product.id(), "CATEGORY_REASSIGNED",
                singleValue("categoryId", before.get("categoryId")), singleValue("categoryId", after.get("categoryId")), reason);
        if (unitChanged) audit.recordProductChange(actor, context(principal), product.id(), "BASE_UNIT_CHANGED",
                singleValue("baseUnitCode", before.get("baseUnitCode")), singleValue("baseUnitCode", after.get("baseUnitCode")), reason);
        return response(product);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProductResponse activate(Jwt principal, UUID id, LifecycleCommand command) {
        UUID actor = requireManager(principal);
        hierarchy.lockForMutation();
        List<Category> categoryRows = categories.findAll(org.springframework.data.domain.Sort.by("id"));
        Product product = lockProduct(id);
        requireVersion(product, command == null ? null : command.expectedVersion());
        if (product.status() != ProductStatus.DRAFT && product.status() != ProductStatus.INACTIVE) {
            throw conflict("Only draft or inactive products can be activated.");
        }
        validateActivationRequirements(product, categoryRows);
        Map<String, Object> before = values(product);
        product.transitionTo(ProductStatus.ACTIVE);
        save(product);
        audit.recordProductChange(actor, context(principal), product.id(), "ACTIVATED", before, values(product), null);
        return response(product);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProductResponse deactivate(Jwt principal, UUID id, LifecycleCommand command) {
        String reason = requiredReason(command);
        return transition(principal, id, command.expectedVersion(), "DEACTIVATED", ProductStatus.ACTIVE,
                ProductStatus.INACTIVE, reason, false);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProductResponse archive(Jwt principal, UUID id, LifecycleCommand command) {
        String reason = requiredReason(command);
        return transition(principal, id, command.expectedVersion(), "ARCHIVED", null,
                ProductStatus.ARCHIVED, reason, true);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProductResponse restore(Jwt principal, UUID id, LifecycleCommand command) {
        String reason = requiredReason(command);
        UUID actor = requireManager(principal);
        hierarchy.lockForMutation();
        List<Category> categoryRows = categories.findAll(org.springframework.data.domain.Sort.by("id"));
        Product product = lockProduct(id);
        requireVersion(product, command.expectedVersion());
        if (product.status() != ProductStatus.ARCHIVED) throw conflict("Only archived products can be restored.");
        Category category = product.categoryId() == null ? null : findCategory(product.categoryId(), categoryRows);
        ensureNotArchived(category);
        if (product.baseUnitCode() != null) requireUnit(product.baseUnitCode());
        Map<String, Object> before = values(product);
        product.transitionTo(ProductStatus.INACTIVE);
        save(product);
        audit.recordProductChange(actor, context(principal), product.id(), "RESTORED", before, values(product), reason);
        return response(product);
    }

    private ProductResponse transition(Jwt principal, UUID id, Long expectedVersion, String action,
                                       ProductStatus requiredStatus, ProductStatus targetStatus,
                                       String reason, boolean allowDraftArchive) {
        UUID actor = requireManager(principal);
        hierarchy.lockForMutation();
        categories.findAll(org.springframework.data.domain.Sort.by("id"));
        Product product = lockProduct(id);
        requireVersion(product, expectedVersion);
        if (allowDraftArchive) {
            if (product.status() != ProductStatus.INACTIVE && product.status() != ProductStatus.DRAFT) {
                throw conflict("Only inactive or draft products can be archived.");
            }
            if (operationalDependencies.hasOperationalReferences(product.id())) {
                throw conflict("Product has operational dependencies and cannot be archived.");
            }
            warehouseMappings.prepareProductArchival(product.id(), actor, context(principal), reason);
        } else if (product.status() != requiredStatus) {
            throw conflict("Product lifecycle transition is not allowed.");
        }
        Map<String, Object> before = values(product);
        product.transitionTo(targetStatus);
        save(product);
        if (targetStatus == ProductStatus.INACTIVE) {
            offerDependencies.productDeactivated(product.id(), actor, context(principal), reason);
        } else if (targetStatus == ProductStatus.ARCHIVED) {
            offerDependencies.productArchived(product.id(), actor, context(principal), reason);
        }
        audit.recordProductChange(actor, context(principal), product.id(), action, before, values(product), reason);
        return response(product);
    }

    private String nextUnusedSku() {
        while (true) {
            String candidate;
            try {
                candidate = skuAllocator.nextCandidate();
            } catch (IllegalStateException exhausted) {
                throw conflict("Automatic SKU allocation is exhausted.");
            }
            if (!products.existsBySku(candidate)) return candidate;
        }
    }

    private void validateActivationRequirements(Product product, List<Category> categoryRows) {
        if (product.categoryId() == null) throw conflict("An active product requires a category.");
        if (product.baseUnitCode() == null) throw conflict("An active product requires a base unit.");
        Category category = findCategory(product.categoryId(), categoryRows);
        if (category.status() != CategoryStatus.ACTIVE) throw conflict("An active product requires an active category.");
        Map<UUID, Category> byId = new LinkedHashMap<>();
        categoryRows.forEach(row -> byId.put(row.id(), row));
        UUID currentId = category.id();
        java.util.HashSet<UUID> visited = new java.util.HashSet<>();
        while (currentId != null) {
            if (!visited.add(currentId)) throw conflict("Product category ancestry contains a cycle.");
            Category current = byId.get(currentId);
            if (current == null || current.status() != CategoryStatus.ACTIVE) {
                throw conflict("Product category ancestry must be active before activation.");
            }
            currentId = current.parentId();
        }
        requireUnit(product.baseUnitCode());
    }

    private Category findCategory(UUID id, List<Category> categoryRows) {
        return categoryRows.stream().filter(category -> category.id().equals(id)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Product category was not found."));
    }

    private static void ensureNotArchived(Category category) {
        if (category != null && category.status() == CategoryStatus.ARCHIVED) {
            throw conflict("Archived categories cannot be assigned to products.");
        }
    }

    private void requireUnit(String code) {
        if (!units.existsById(code)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Base unit was not found.");
    }

    private Product lockProduct(UUID id) {
        if (id == null) throw notFound();
        return products.findLockedById(id).orElseThrow(ProductCatalogueService::notFound);
    }

    private Product find(UUID id) {
        if (id == null) throw notFound();
        return products.findById(id).orElseThrow(ProductCatalogueService::notFound);
    }

    private UUID requireManager(Jwt principal) { return authorization.requireCapability(principal, AuthorizationService.GlobalCapability.PRODUCT_MANAGE); }
    private String context(Jwt principal) { return authorization.globalAuthorizationContext(principal,AuthorizationService.GlobalCapability.PRODUCT_MANAGE); }

    private void save(Product product) {
        try {
            products.saveAndFlush(product);
        } catch (DataIntegrityViolationException duplicate) {
            throw conflict("Product SKU or master-data reference conflicts with an existing record.");
        } catch (OptimisticLockingFailureException stale) {
            throw conflict("Product was changed by another request; reload it and retry.");
        }
    }

    private static void requireVersion(Product product, Long expectedVersion) {
        if (expectedVersion == null || !expectedVersion.equals(product.version())) {
            throw conflict("Product was changed by another request; reload it and retry.");
        }
    }

    private static void ensureWritable(Product product) {
        if (product.status() == ProductStatus.ARCHIVED) throw conflict("Archived products are read-only; restore before changing them.");
    }

    static String canonicalUnit(String code) {
        if (code == null) return null;
        String canonical = code.strip().toUpperCase(java.util.Locale.ROOT);
        if (!canonical.matches("[A-Z]{1,3}")) throw new IllegalArgumentException("Base unit code must contain one to three letters.");
        return canonical;
    }

    private static String requiredText(String value, int max, String label) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(label + " is required.");
        String normalized = value.strip();
        if (normalized.length() > max) throw new IllegalArgumentException(label + " must not exceed " + max + " characters.");
        return normalized;
    }

    private static String optionalText(String value, int max, String label) {
        return value == null || value.isBlank() ? null : requiredText(value, max, label);
    }

    private static String optionalReason(String reason) {
        return reason == null || reason.isBlank() ? null : requiredText(reason, 2000, "Reason");
    }

    private static String requiredReason(LifecycleCommand command) {
        if (command == null) throw new IllegalArgumentException("Lifecycle change fields are required.");
        return requiredText(command.reason(), 2000, "A reason");
    }

    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Page must be non-negative and size must be from 1 to 100.");
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Product was not found.");
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private static ProductResponse response(Product product) {
        return new ProductResponse(product.id(), product.sku(), product.name(), product.categoryId(), product.baseUnitCode(),
                product.description(), product.brand(), product.manufacturer(), product.modelNumber(), product.status(),
                product.createdAt(), product.updatedAt(), product.version());
    }

    private static Map<String, Object> values(Product product) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("sku", product.sku());
        values.put("name", product.name());
        values.put("categoryId", product.categoryId());
        values.put("baseUnitCode", product.baseUnitCode());
        values.put("description", product.description());
        values.put("brand", product.brand());
        values.put("manufacturer", product.manufacturer());
        values.put("modelNumber", product.modelNumber());
        values.put("status", product.status().name());
        return values;
    }

    private static Map<String, Object> singleValue(String key, Object value) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(key, value);
        return values;
    }

    public record CreateProduct(String sku, String name, UUID categoryId, String baseUnitCode, String description,
                                String brand, String manufacturer, String modelNumber) { }
    public record UpdateProduct(String name, UUID categoryId, String baseUnitCode, String description, String brand,
                                String manufacturer, String modelNumber, Long expectedVersion, String reason) { }
    public record LifecycleCommand(Long expectedVersion, String reason) { }
    public record ProductFilter(String search, UUID categoryId, String baseUnitCode, ProductStatus status, int page, int size) { }
    public record ProductResponse(UUID id, String sku, String name, UUID categoryId, String baseUnitCode,
                                  String description, String brand, String manufacturer, String modelNumber,
                                  ProductStatus status, Instant createdAt, Instant updatedAt, Long version) { }
    public record ProductPage(List<ProductResponse> items, int page, int size, long total) { }
}
