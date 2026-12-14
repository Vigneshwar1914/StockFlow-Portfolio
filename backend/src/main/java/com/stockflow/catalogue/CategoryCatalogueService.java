package com.stockflow.catalogue;

import com.stockflow.employee.AuthorizationService;
import com.stockflow.platform.audit.BusinessAuditService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class CategoryCatalogueService {
    private static final int MAX_DEPTH = 3;
    private final CategoryRepository categories;
    private final CategoryCatalogueStore catalogue;
    private final CategoryHierarchyStore hierarchy;
    private final ProductCategoryDependencyStore productDependencies;
    private final AuthorizationService authorization;
    private final BusinessAuditService audit;

    CategoryCatalogueService(CategoryRepository categories, CategoryCatalogueStore catalogue,
                             CategoryHierarchyStore hierarchy, ProductCategoryDependencyStore productDependencies,
                             AuthorizationService authorization,
                             BusinessAuditService audit) {
        this.categories = categories;
        this.catalogue = catalogue;
        this.hierarchy = hierarchy;
        this.productDependencies = productDependencies;
        this.authorization = authorization;
        this.audit = audit;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CategoryResponse create(Jwt principal, CreateCategory input) {
        UUID actor = requireManager(principal);
        if (input == null) throw new IllegalArgumentException("Category fields are required.");
        String code = Category.canonicalCode(input.code());
        String name = Category.displayName(input.name());
        String description = Category.description(input.description());
        hierarchy.lockForMutation();
        Map<UUID, Category> byId = loadCategories();
        validateParent(input.parentId(), byId);
        validateDepth(input.parentId(), 1, byId);
        ensureSiblingNameAvailable(input.parentId(), name, null, byId);
        Category category = Category.create(code, name, description, input.parentId());
        try {
            category = categories.saveAndFlush(category);
        } catch (DataIntegrityViolationException duplicate) {
            throw conflict("Category code or sibling name is already in use.");
        }
        audit.recordCategoryChange(actor, authorization.globalAuthorizationContext(principal,AuthorizationService.GlobalCapability.CATEGORY_MANAGE),category.id(), "CREATED", null, values(category), null);
        return response(category);
    }

    public CategoryResponse get(Jwt principal, UUID id) {
        authorization.requireActiveEmployee(principal);
        return response(find(id));
    }

    public CategoryPage list(Jwt principal, CategoryFilter filter) {
        authorization.requireActiveEmployee(principal);
        if (filter == null) filter = new CategoryFilter(null, null, null, 0, 25);
        validatePage(filter.page(), filter.size());
        if (filter.search() != null && filter.search().length() > 120) throw new IllegalArgumentException("Search is too long.");
        return catalogue.list(filter);
    }

    public List<CategoryTreeNode> tree(Jwt principal) {
        authorization.requireActiveEmployee(principal);
        List<Category> rows = categories.findAll(org.springframework.data.domain.Sort.by("id"));
        Map<UUID, TreeBuilder> nodes = new LinkedHashMap<>();
        for (Category category : rows) nodes.put(category.id(), new TreeBuilder(category));
        List<TreeBuilder> roots = new ArrayList<>();
        for (Category category : rows) {
            TreeBuilder node = nodes.get(category.id());
            TreeBuilder parent = nodes.get(category.parentId());
            if (parent == null) roots.add(node);
            else parent.children.add(node);
        }
        return roots.stream().sorted(java.util.Comparator
                        .comparing((TreeBuilder node) -> Category.normalizedName(node.category.name()))
                        .thenComparing(node -> node.category.id()))
                .map(TreeBuilder::freezeRecursive).toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CategoryResponse update(Jwt principal, UUID id, UpdateCategory input) {
        UUID actor = requireManager(principal);
        if (input == null) throw new IllegalArgumentException("Category fields are required.");
        String name = Category.displayName(input.name());
        String description = Category.description(input.description());
        hierarchy.lockForMutation();
        Map<UUID, Category> byId = loadCategories();
        Category category = required(byId.get(id));
        ensureWritable(category);
        requireVersion(category, input.expectedVersion());
        ensureSiblingNameAvailable(category.parentId(), name, category.id(), byId);
        Map<String, Object> before = values(category);
        category.update(name, description);
        save(category);
        audit.recordCategoryChange(actor, authorization.globalAuthorizationContext(principal,AuthorizationService.GlobalCapability.CATEGORY_MANAGE),category.id(), "UPDATED", before, values(category), null);
        return response(category);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CategoryResponse reparent(Jwt principal, UUID id, ReparentCategory input) {
        UUID actor = requireManager(principal);
        if (input == null) throw new IllegalArgumentException("Reparenting fields are required.");
        String reason = requireReason(input.reason());
        hierarchy.lockForMutation();
        List<Category> rows = categories.findAll();
        Map<UUID, Category> byId = index(rows);
        Category category = required(byId.get(id));
        ensureWritable(category);
        requireVersion(category, input.expectedVersion());
        if (java.util.Objects.equals(category.parentId(), input.parentId())) return response(category);
        if (input.parentId() != null) required(byId.get(input.parentId()));
        validateNoCycle(category.id(), input.parentId(), byId);
        validateDepth(input.parentId(), subtreeHeight(category.id(), byId), byId);
        ensureSiblingNameAvailable(input.parentId(), category.name(), category.id(), byId);
        if (category.status() == CategoryStatus.ACTIVE) validateActiveAncestors(input.parentId(), byId);
        Map<String, Object> before = values(category);
        category.moveTo(input.parentId());
        save(category);
        audit.recordCategoryChange(actor, authorization.globalAuthorizationContext(principal,AuthorizationService.GlobalCapability.CATEGORY_MANAGE),category.id(), "REPARENTED", before, values(category), reason);
        return response(category);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CategoryResponse deactivate(Jwt principal, UUID id, LifecycleCommand command) {
        return transition(principal, id, command, "DEACTIVATED", CategoryStatus.ACTIVE, CategoryStatus.INACTIVE,
                (category, byId) -> {
                    if (hasActiveDescendant(category.id(), byId)) throw conflict("Deactivate active descendants before deactivating this category.");
                    if (!productDependencies.lockActiveProductsReferencing(subtreeIds(category.id(), byId)).isEmpty()) {
                        throw conflict("Active products depend on this category or one of its descendants.");
                    }
                });
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CategoryResponse reactivate(Jwt principal, UUID id, LifecycleCommand command) {
        return transition(principal, id, command, "REACTIVATED", CategoryStatus.INACTIVE, CategoryStatus.ACTIVE,
                (category, byId) -> validateActiveAncestors(category.parentId(), byId));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CategoryResponse archive(Jwt principal, UUID id, LifecycleCommand command) {
        return transition(principal, id, command, "ARCHIVED", CategoryStatus.INACTIVE, CategoryStatus.ARCHIVED,
                (category, byId) -> {
                    if (hasActiveDescendant(category.id(), byId)) throw conflict("Deactivate active descendants before archiving this category.");
                    if (!productDependencies.lockNonArchivedProductsReferencing(category.id()).isEmpty()) {
                        throw conflict("Non-archived products still reference this category.");
                    }
                });
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CategoryResponse restore(Jwt principal, UUID id, LifecycleCommand command) {
        return transition(principal, id, command, "RESTORED", CategoryStatus.ARCHIVED, CategoryStatus.INACTIVE,
                (category, byId) -> { });
    }

    private CategoryResponse transition(Jwt principal, UUID id, LifecycleCommand command, String action,
                                        CategoryStatus expectedStatus, CategoryStatus targetStatus,
                                        CategoryCheck check) {
        UUID actor = requireManager(principal);
        if (command == null) throw new IllegalArgumentException("Lifecycle change fields are required.");
        String reason = requireReason(command.reason());
        hierarchy.lockForMutation();
        Map<UUID, Category> byId = loadCategories();
        Category category = required(byId.get(id));
        requireVersion(category, command.expectedVersion());
        if (category.status() != expectedStatus) throw conflict("Category lifecycle transition is not allowed.");
        check.validate(category, byId);
        Map<String, Object> before = values(category);
        category.transitionTo(targetStatus);
        save(category);
        audit.recordCategoryChange(actor, authorization.globalAuthorizationContext(principal,AuthorizationService.GlobalCapability.CATEGORY_MANAGE),category.id(), action, before, values(category), reason);
        return response(category);
    }

    private UUID requireManager(Jwt principal) {
        return authorization.requireCapability(principal, AuthorizationService.GlobalCapability.CATEGORY_MANAGE);
    }

    private Category find(UUID id) {
        if (id == null) throw notFound();
        return categories.findById(id).orElseThrow(CategoryCatalogueService::notFound);
    }

    private Map<UUID, Category> loadCategories() { return index(categories.findAll()); }

    private static Map<UUID, Category> index(List<Category> rows) {
        Map<UUID, Category> byId = new HashMap<>();
        rows.forEach(category -> byId.put(category.id(), category));
        return byId;
    }

    private static void validateParent(UUID parentId, Map<UUID, Category> byId) {
        if (parentId == null) return;
        Category parent = required(byId.get(parentId));
        if (parent.status() != CategoryStatus.ACTIVE) throw conflict("An active category requires an active parent.");
        validateActiveAncestors(parent.id(), byId);
    }

    private static void ensureSiblingNameAvailable(UUID parentId, String name, UUID excludedId,
                                                   Map<UUID, Category> byId) {
        String normalized = Category.normalizedName(name);
        boolean duplicate = byId.values().stream().anyMatch(candidate -> !candidate.id().equals(excludedId)
                && java.util.Objects.equals(candidate.parentId(), parentId)
                && Category.normalizedName(candidate.name()).equals(normalized));
        if (duplicate) throw conflict("A category with this name already exists under the selected parent.");
    }

    private static void validateActiveAncestors(UUID categoryId, Map<UUID, Category> byId) {
        Set<UUID> visited = new HashSet<>();
        UUID currentId = categoryId;
        while (currentId != null) {
            if (!visited.add(currentId)) throw conflict("Category hierarchy contains a cycle.");
            Category current = required(byId.get(currentId));
            if (current.status() != CategoryStatus.ACTIVE) throw conflict("An active category requires active ancestors.");
            currentId = current.parentId();
        }
    }

    private static void validateNoCycle(UUID categoryId, UUID parentId, Map<UUID, Category> byId) {
        Set<UUID> visited = new HashSet<>();
        UUID currentId = parentId;
        while (currentId != null) {
            if (currentId.equals(categoryId) || !visited.add(currentId)) throw conflict("Category reparenting would create a cycle.");
            currentId = required(byId.get(currentId)).parentId();
        }
    }

    private static void validateDepth(UUID parentId, int subtreeHeight, Map<UUID, Category> byId) {
        int newDepth = parentId == null ? 1 : depth(parentId, byId) + 1;
        if (newDepth + subtreeHeight - 1 > MAX_DEPTH) throw conflict("Category hierarchy cannot exceed three levels.");
    }

    private static int subtreeHeight(UUID id, Map<UUID, Category> byId) {
        int max = 1;
        for (Category candidate : byId.values()) {
            if (!candidate.id().equals(id) && isDescendant(candidate, id, byId)) {
                max = Math.max(max, distance(candidate.id(), id, byId) + 1);
            }
        }
        return max;
    }

    private static boolean hasActiveDescendant(UUID id, Map<UUID, Category> byId) {
        return byId.values().stream().anyMatch(candidate -> candidate.status() == CategoryStatus.ACTIVE
                && !candidate.id().equals(id) && isDescendant(candidate, id, byId));
    }

    private static List<UUID> subtreeIds(UUID rootId, Map<UUID, Category> byId) {
        return byId.values().stream().filter(candidate -> candidate.id().equals(rootId)
                        || isDescendant(candidate, rootId, byId))
                .map(Category::id).sorted().toList();
    }

    private static boolean isDescendant(Category category, UUID ancestorId, Map<UUID, Category> byId) {
        UUID parentId = category.parentId();
        Set<UUID> visited = new HashSet<>();
        while (parentId != null && visited.add(parentId)) {
            if (parentId.equals(ancestorId)) return true;
            Category parent = byId.get(parentId);
            if (parent == null) break;
            parentId = parent.parentId();
        }
        return false;
    }

    private static int distance(UUID descendantId, UUID ancestorId, Map<UUID, Category> byId) {
        int distance = 0;
        UUID parentId = required(byId.get(descendantId)).parentId();
        while (parentId != null) {
            distance++;
            if (parentId.equals(ancestorId)) return distance;
            parentId = required(byId.get(parentId)).parentId();
        }
        return 0;
    }

    private static int depth(UUID id, Map<UUID, Category> byId) {
        int depth = 1;
        Set<UUID> visited = new HashSet<>();
        Category current = required(byId.get(id));
        visited.add(current.id());
        while (current.parentId() != null) {
            if (!visited.add(current.parentId())) throw conflict("Category hierarchy contains a cycle.");
            current = required(byId.get(current.parentId()));
            depth++;
        }
        return depth;
    }

    private void save(Category category) {
        try {
            categories.saveAndFlush(category);
        } catch (DataIntegrityViolationException duplicate) {
            throw conflict("Category code or sibling name is already in use.");
        } catch (OptimisticLockingFailureException stale) {
            throw conflict("Category was changed by another request; reload it and retry.");
        }
    }

    private static void requireVersion(Category category, Long expectedVersion) {
        if (expectedVersion == null || !expectedVersion.equals(category.version())) {
            throw conflict("Category was changed by another request; reload it and retry.");
        }
    }

    private static void ensureWritable(Category category) {
        if (category.status() == CategoryStatus.ARCHIVED) throw conflict("Archived categories are read-only; restore before changing them.");
    }

    private static String requireReason(String reason) {
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("A reason is required for this category change.");
        return reason.strip();
    }

    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Page must be non-negative and size must be from 1 to 100.");
    }

    private static Category required(Category category) {
        if (category == null) throw notFound();
        return category;
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Category was not found.");
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private static CategoryResponse response(Category category) {
        return new CategoryResponse(category.id(), category.code(), category.name(), Category.normalizedName(category.name()),
                category.description(), category.parentId(), category.status(), category.createdAt(), category.updatedAt(), category.version());
    }

    private static Map<String, Object> values(Category category) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("code", category.code());
        values.put("name", category.name());
        values.put("normalizedName", Category.normalizedName(category.name()));
        values.put("description", category.description());
        values.put("parentId", category.parentId());
        values.put("status", category.status().name());
        return values;
    }

    private final class TreeBuilder {
        private final Category category;
        private final List<TreeBuilder> children = new ArrayList<>();
        private TreeBuilder(Category category) { this.category = category; }
        private CategoryTreeNode freezeRecursive() {
            return responseNode(category, children.stream().sorted(java.util.Comparator
                    .comparing((TreeBuilder node) -> Category.normalizedName(node.category.name()))
                    .thenComparing(node -> node.category.id()))
                    .map(TreeBuilder::freezeRecursive).toList());
        }
        private CategoryTreeNode responseNode(Category item, List<CategoryTreeNode> childNodes) {
            CategoryResponse response = CategoryCatalogueService.response(item);
            return new CategoryTreeNode(response.id(), response.code(), response.name(), response.normalizedName(),
                    response.description(), response.parentId(), response.status(), response.createdAt(), response.updatedAt(),
                    response.version(), childNodes);
        }
    }

    @FunctionalInterface
    private interface CategoryCheck { void validate(Category category, Map<UUID, Category> byId); }

    public record CreateCategory(String code, String name, String description, UUID parentId) { }
    public record UpdateCategory(String name, String description, Long expectedVersion) { }
    public record ReparentCategory(UUID parentId, String reason, Long expectedVersion) { }
    public record LifecycleCommand(Long expectedVersion, String reason) { }
    public record CategoryFilter(String search, CategoryStatus status, UUID parentId, int page, int size) { }
    public record CategoryResponse(UUID id, String code, String name, String normalizedName, String description,
                                   UUID parentId, CategoryStatus status, Instant createdAt, Instant updatedAt, Long version) { }
    public record CategoryPage(List<CategoryResponse> items, int page, int size, long total) { }
    public record CategoryTreeNode(UUID id, String code, String name, String normalizedName, String description,
                                   UUID parentId, CategoryStatus status, Instant createdAt, Instant updatedAt,
                                   Long version, List<CategoryTreeNode> children) { }
}
