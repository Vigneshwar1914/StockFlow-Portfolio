package com.stockflow.catalogue;

import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class CategoryCatalogueIT {
    @Autowired CategoryCatalogueService categories;
    @Autowired UnitCatalogueService units;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void createsThreeLevelsAndRejectsFourthLevel() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var root = create(admin, "ROOT", "Garden");
            var child = child(admin, root, "CHILD", "Seeds");
            var grandchild = child(admin, child, "LEAF", "Tomato");
            assertThatConflict(() -> child(admin, grandchild, "TOO-DEEP", "Hybrid"));
            assertThat(categories.tree(admin).stream().filter(node -> node.id().equals(root.id())).toList()).singleElement().satisfies(node -> {
                assertThat(node.id()).isEqualTo(root.id());
                assertThat(node.children()).singleElement().satisfies(childNode ->
                        assertThat(childNode.children()).singleElement().satisfies(leaf -> assertThat(leaf.id()).isEqualTo(grandchild.id())));
            });
        });
    }

    @Test
    void namesAreUniqueWithinParentButMayRepeatUnderDifferentParents() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var root = create(admin, "ROOT-A", " Garden ");
            assertThat(root.name()).isEqualTo("Garden");
            assertThat(root.normalizedName()).isEqualTo("garden");
            var otherRoot = create(admin, "ROOT-B", "Orchard");
            child(admin, root, "A-CHILD", "Seeds");
            child(admin, otherRoot, "B-CHILD", " seeds ");
            assertThatConflict(() -> create(admin, "DUP-ROOT", "GARDEN"));
            assertThatConflict(() -> child(admin, root, "DUP-CHILD", "SEEDS"));
        });
    }

    @Test
    void categoryCodesAreCanonicalAndRemainImmutableAndReserved() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var category = categories.create(admin,
                    new CategoryCatalogueService.CreateCategory(" fresh_goods-1 ", "Fresh goods", null, null));
            assertThat(category.code()).isEqualTo("FRESH_GOODS-1");
            assertThat(category.status()).isEqualTo(CategoryStatus.ACTIVE);
            categories.update(admin, category.id(),
                    new CategoryCatalogueService.UpdateCategory("Other", null, category.version()));
            assertThat(categories.get(admin, category.id()).code()).isEqualTo("FRESH_GOODS-1");
            categories.deactivate(admin, category.id(), command(1L, "Retired from assortment"));
            categories.archive(admin, category.id(), command(2L, "No longer maintained"));
            assertThatConflict(() -> create(admin, "FRESH_GOODS-1", "Replacement"));
        });
    }

    @Test
    void rejectsSelfParentCyclesAndSubtreeDepthOverflow() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var root = create(admin, "ROOT", "Root");
            var child = child(admin, root, "CHILD", "Child");
            var leaf = child(admin, child, "LEAF", "Leaf");
            var other = create(admin, "OTHER", "Other");
            var otherChild = child(admin, other, "OTHER-CHILD", "Other child");

            assertThatConflict(() -> categories.reparent(admin, root.id(),
                    new CategoryCatalogueService.ReparentCategory(root.id(), "Invalid self-parent", root.version())));
            assertThatConflict(() -> categories.reparent(admin, root.id(),
                    new CategoryCatalogueService.ReparentCategory(leaf.id(), "Would create cycle", root.version())));
            assertThatConflict(() -> categories.reparent(admin, otherChild.id(),
                    new CategoryCatalogueService.ReparentCategory(leaf.id(), "Would exceed depth", otherChild.version())));
            assertThat(categories.get(admin, otherChild.id()).parentId()).isEqualTo(other.id());
        });
    }

    @Test
    void lifecycleTransitionsRequireValidAncestorsAndDoNotCascade() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var root = create(admin, "ROOT", "Root");
            var child = child(admin, root, "CHILD", "Child");
            assertThatConflict(() -> categories.deactivate(admin, root.id(), command(root.version(), "Close root")));

            var inactiveChild = categories.deactivate(admin, child.id(), command(child.version(), "Pause child"));
            assertThat(inactiveChild.status()).isEqualTo(CategoryStatus.INACTIVE);
            var inactiveRoot = categories.deactivate(admin, root.id(), command(root.version(), "Pause root"));
            assertThat(inactiveRoot.status()).isEqualTo(CategoryStatus.INACTIVE);
            assertThatConflict(() -> categories.reactivate(admin, child.id(), command(inactiveChild.version(), "Resume child")));

            var activeRoot = categories.reactivate(admin, root.id(), command(inactiveRoot.version(), "Resume root"));
            var activeChild = categories.reactivate(admin, child.id(), command(inactiveChild.version(), "Resume child"));
            assertThat(activeRoot.status()).isEqualTo(CategoryStatus.ACTIVE);
            assertThat(activeChild.status()).isEqualTo(CategoryStatus.ACTIVE);

            assertThatConflict(() -> categories.archive(admin, root.id(), command(activeRoot.version(), "Archive root")));
            var inactiveAgain = categories.deactivate(admin, child.id(), command(activeChild.version(), "Pause child"));
            var pausedRoot = categories.deactivate(admin, root.id(), command(activeRoot.version(), "Pause root"));
            var archived = categories.archive(admin, pausedRoot.id(), command(pausedRoot.version(), "Archive root"));
            assertThat(archived.status()).isEqualTo(CategoryStatus.ARCHIVED);
            var restored = categories.restore(admin, archived.id(), command(archived.version(), "Restore for review"));
            assertThat(restored.status()).isEqualTo(CategoryStatus.INACTIVE);
            assertThat(categories.get(admin, child.id()).status()).isEqualTo(CategoryStatus.INACTIVE);
            assertThat(inactiveAgain.status()).isEqualTo(CategoryStatus.INACTIVE);
        });
    }

    @Test
    void updateAndReparentUseExpectedVersionAndRequiredReasons() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var root = create(admin, "ROOT", "Root");
            var other = create(admin, "OTHER", "Other");
            var updated = categories.update(admin, root.id(),
                    new CategoryCatalogueService.UpdateCategory("Updated", "Description", root.version()));
            assertThatConflict(() -> categories.update(admin, root.id(),
                    new CategoryCatalogueService.UpdateCategory("Stale", null, root.version())));
            assertThatThrownBy(() -> categories.reparent(admin, root.id(),
                    new CategoryCatalogueService.ReparentCategory(other.id(), " ", updated.version())))
                    .isInstanceOf(IllegalArgumentException.class);
            var moved = categories.reparent(admin, root.id(),
                    new CategoryCatalogueService.ReparentCategory(other.id(), "Reorganize catalogue", updated.version()));
            assertThat(moved.parentId()).isEqualTo(other.id());
        });
    }

    @Test
    void paginatedSearchFiltersAndTreeReturnConsistentCategories() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
            var first = create(admin, "GARDEN-" + suffix, "Garden");
            child(admin, first, "SEEDS-" + suffix, "Seeds");
            var second = create(admin, "TOOLS-" + suffix, "Tools");
            categories.deactivate(admin, second.id(), command(second.version(), "Seasonal pause"));

            var roots = categories.list(admin, new CategoryCatalogueService.CategoryFilter(suffix, null, null, 0, 1));
            assertThat(roots.items()).hasSize(1);
            assertThat(roots.total()).isEqualTo(3);
            var active = categories.list(admin, new CategoryCatalogueService.CategoryFilter(suffix, CategoryStatus.ACTIVE, null, 0, 25));
            assertThat(active.items()).hasSize(2);
            var children = categories.list(admin, new CategoryCatalogueService.CategoryFilter(null, null, first.id(), 0, 25));
            assertThat(children.items()).extracting(CategoryCatalogueService.CategoryResponse::code).containsExactly("SEEDS-" + suffix);
            assertThat(categories.list(admin, new CategoryCatalogueService.CategoryFilter("absent-" + suffix, null, null, 0, 25)).total()).isZero();
        });
    }

    @Test
    void allElevenReferenceUnitsAreAvailableAndQuantityPolicyMatchesClassification() {
        rollback(() -> {
            Jwt user = principal("INVENTORY_MANAGER");
            var all = units.list(user);
            assertThat(all).hasSize(11);
            assertThat(all).extracting(UnitCatalogueService.UnitResponse::code)
                    .containsExactly("BOX", "CTN", "G", "KG", "L", "M", "ML", "PCS", "PK", "PR", "SET");
            assertThat(units.get(user, "KG").classification()).isEqualTo(QuantityClassification.DECIMAL);
            assertThat(units.get(user, "BOX").classification()).isEqualTo(QuantityClassification.WHOLE);
            assertThatThrownBy(() -> units.get(user, "UNKNOWN")).isInstanceOf(ResponseStatusException.class);
        });
    }

    @Test
    void warehouseScopedInventoryManagerCannotMutateGlobalCatalogueAndRevokedSessionsAreRejected() {
        rollback(() -> {
            Jwt inventory = principal("INVENTORY_MANAGER");
            assertThatThrownBy(() -> create(inventory, "NO-GLOBAL", "Denied"))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            Jwt auditor = principal("AUDITOR");
            assertThatThrownBy(() -> create(auditor, "NO-AUDIT", "Denied"))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            Jwt revoked = principal("SUPER_ADMIN");
            jdbc.update("UPDATE authentication_sessions SET revoked_at=CURRENT_TIMESTAMP(6), revoke_reason='LOGOUT' WHERE id=?",
                    bytes(UUID.fromString(revoked.getClaimAsString("sid"))));
            assertThatThrownBy(() -> create(revoked, "NO-SESSION", "Denied"))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?, 'INVENTORY_MANAGER',?)",
                    bytes(UUID.randomUUID()),bytes(UUID.fromString(inventory.getSubject())),bytes(UUID.fromString(inventory.getSubject())));
            var granted=create(inventory,"GLOBAL-INVENTORY","Allowed");
            assertThat(granted.code()).isEqualTo("GLOBAL-INVENTORY");
            assertThat(jdbc.queryForObject("SELECT authorization_context FROM business_audit_events WHERE resource_id=?",String.class,bytes(granted.id())))
                    .isEqualTo("GLOBAL:INVENTORY_MANAGER");
        });
    }

    @Test
    void catalogueChangesWriteBusinessAuditWithBeforeAfterAndReason() {
        rollback(() -> {
            Jwt admin = principal("SUPER_ADMIN");
            var root = create(admin, "AUDITED", "Before");
            var target = create(admin, "AUDIT-TARGET", "Target");
            var update = categories.update(admin, root.id(),
                    new CategoryCatalogueService.UpdateCategory("After", null, root.version()));
            categories.reparent(admin, update.id(),
                    new CategoryCatalogueService.ReparentCategory(target.id(), "Move under target", update.version()));
            var rows = jdbc.queryForList("SELECT resource_type, resource_id, action, authorization_context, reason, before_values, after_values "
                    + "FROM business_audit_events WHERE resource_id=? ORDER BY occurred_at, id", bytes(root.id()));
            assertThat(rows).hasSize(3);
            assertThat(rows.get(0).get("resource_type")).isEqualTo("CATEGORY");
            assertThat(rows.get(0).get("action")).isEqualTo("CREATED");
            assertThat(rows.get(0).get("authorization_context")).isEqualTo("SUPER_ADMIN:GLOBAL");
            assertThat(rows.get(1).get("action")).isEqualTo("UPDATED");
            assertThat(rows.get(2).get("reason")).isEqualTo("Move under target");
        });
    }

    @Test
    void concurrentDuplicateCreationAndOpposingReparentsCannotCorruptHierarchy() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        Jwt[] actors = new TransactionTemplate(transactions).execute(status -> new Jwt[] {
                principal("SUPER_ADMIN"), principal("SUPER_ADMIN")
        });
        String raceCode = "RACE-" + suffix;
        try {
            var roots = new TransactionTemplate(transactions).execute(status -> new CategoryCatalogueService.CategoryResponse[] {
                    create(actors[0], "CONCURRENT-A-" + suffix, "Concurrent A " + suffix),
                    create(actors[0], "CONCURRENT-B-" + suffix, "Concurrent B " + suffix)
            });
            try (var pool = Executors.newFixedThreadPool(2)) {
                var barrier = new CyclicBarrier(2);
                var one = pool.submit(() -> concurrentCreate(barrier, actors[0], raceCode));
                var two = pool.submit(() -> concurrentCreate(barrier, actors[1], raceCode));
                List<Boolean> created = List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS));
                assertThat(created).containsExactlyInAnyOrder(true, false);
            }
            try (var pool = Executors.newFixedThreadPool(2)) {
                var barrier = new CyclicBarrier(2);
                var first = pool.submit(() -> concurrentReparent(barrier, actors[0], roots[0], roots[1]));
                var second = pool.submit(() -> concurrentReparent(barrier, actors[1], roots[1], roots[0]));
                assertThat(List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS)))
                        .containsExactlyInAnyOrder(true, false);
            }
            var parents = jdbc.queryForList("SELECT parent_id FROM categories WHERE id IN (?,?)",
                    byte[].class, bytes(roots[0].id()), bytes(roots[1].id()));
            assertThat(parents.stream().filter(p -> p != null).count()).isEqualTo(1);
        } finally {
            cleanupConcurrentHierarchy(suffix, raceCode, actors);
        }
    }

    private void cleanupConcurrentHierarchy(String suffix, String raceCode, Jwt[] actors) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            List<byte[]> categoryIds = jdbc.queryForList("SELECT id FROM categories WHERE category_code IN (?,?,?)",
                    byte[].class, "CONCURRENT-A-" + suffix, "CONCURRENT-B-" + suffix, raceCode);
            for (byte[] categoryId : categoryIds) {
                jdbc.update("DELETE FROM business_audit_events WHERE resource_type='CATEGORY' AND resource_id=?", categoryId);
                jdbc.update("UPDATE categories SET parent_id=NULL WHERE id=?", categoryId);
            }
            for (byte[] categoryId : categoryIds) jdbc.update("DELETE FROM categories WHERE id=?", categoryId);
            for (Jwt actor : actors) {
                byte[] employeeId = bytes(UUID.fromString(actor.getSubject()));
                jdbc.update("DELETE FROM business_audit_events WHERE actor_employee_id=?", employeeId);
                jdbc.update("DELETE FROM employee_role_assignments WHERE employee_id=?", employeeId);
                jdbc.update("DELETE FROM authentication_sessions WHERE employee_id=?", employeeId);
                jdbc.update("DELETE FROM employees WHERE id=?", employeeId);
            }
        });
    }

    private boolean concurrentCreate(CyclicBarrier barrier, Jwt actor, String code) throws Exception {
        barrier.await(10, TimeUnit.SECONDS);
        try { categories.create(actor, new CategoryCatalogueService.CreateCategory(code, "Race " + code, null, null)); return true; }
        catch (ResponseStatusException conflict) { return false; }
    }

    private boolean concurrentReparent(CyclicBarrier barrier, Jwt actor,
            CategoryCatalogueService.CategoryResponse child, CategoryCatalogueService.CategoryResponse parent) throws Exception {
        barrier.await(10, TimeUnit.SECONDS);
        try { categories.reparent(actor, child.id(), new CategoryCatalogueService.ReparentCategory(parent.id(), "Concurrent move", child.version())); return true; }
        catch (ResponseStatusException conflict) { return false; }
    }

    private CategoryCatalogueService.CategoryResponse create(Jwt actor, String code, String name) {
        return categories.create(actor, new CategoryCatalogueService.CreateCategory(code, name, null, null));
    }

    private CategoryCatalogueService.CategoryResponse child(Jwt actor,
            CategoryCatalogueService.CategoryResponse parent, String code, String name) {
        return categories.create(actor, new CategoryCatalogueService.CreateCategory(code, name, null, parent.id()));
    }

    private static CategoryCatalogueService.LifecycleCommand command(long version, String reason) {
        return new CategoryCatalogueService.LifecycleCommand(version, reason);
    }

    private void rollback(Runnable work) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> { work.run(); status.setRollbackOnly(); });
    }

    private Jwt principal(String role) {
        UUID id = UUID.randomUUID();
        String employeeCode = "SF-" + id.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id, employee_code, email, first_name, lifecycle_status) VALUES (?,?,?,?, 'ACTIVE')",
                bytes(id), employeeCode, id + "@stockflow.test", "Catalog test");
        UUID warehouse = null;
        if (!"SUPER_ADMIN".equals(role)) {
            warehouse = UUID.randomUUID();
            jdbc.update("INSERT INTO warehouses(id, warehouse_code, name) VALUES (?,?,?)", bytes(warehouse),
                    "WH-" + warehouse.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT), "Test warehouse");
            UUID assignment = UUID.randomUUID();
            jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES (?,?,?)",
                    bytes(assignment), bytes(id), bytes(warehouse));
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES (?,?,?,?,?)",
                    bytes(UUID.randomUUID()), bytes(id), role, bytes(assignment), bytes(warehouse));
        } else {
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES (?,?,'SUPER_ADMIN')",
                    bytes(UUID.randomUUID()), bytes(id));
        }
        UUID session = UUID.randomUUID();
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at) VALUES (?,?,0,CURRENT_TIMESTAMP(6) + INTERVAL 8 HOUR)",
                bytes(session), bytes(id));
        return Jwt.withTokenValue("test-principal").header("alg", "RS256").subject(id.toString())
                .claim("sid", session.toString()).claim("authorization_version", 0L).build();
    }

    private static byte[] bytes(UUID id) {
        return id == null ? null : ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    private static void assertThatConflict(Runnable operation) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(ResponseStatusException.class,
                exception -> assertThat(exception.getStatusCode().value()).isEqualTo(409));
    }
}
