package com.stockflow.inventory;

import com.stockflow.catalogue.QuantityClassification;
import com.stockflow.catalogue.QuantityRules;
import com.stockflow.employee.AuthorizationService;
import com.stockflow.platform.audit.BusinessAuditService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Inventory-owned mapping and balance foundation. Operational posting workflows are deliberately absent. */
@Service
@Transactional(readOnly = true)
public class ProductWarehouseMappingService {
    private static final int MAX_PAGE_SIZE = 100;
    private static final List<String> NEW_OPERATIONS = List.of("PROCUREMENT", "SALES_ORDER", "INCOMING_TRANSFER", "OUTGOING_TRANSFER");
    private static final List<String> UNIMPLEMENTED_OPERATIONS = List.of("PHYSICAL_RECEIPT", "PHYSICAL_DISPATCH",
            "EXISTING_COMMITMENT", "OUTGOING_CLEARANCE", "RECONCILIATION", "CORRECTION");
    private static final List<String> FUTURE_DEPENDENCIES = List.of("STOCK_POSTINGS", "RESERVATIONS", "PROCUREMENT_COMMITMENTS",
            "SALES_COMMITMENTS", "TRANSFERS", "CUSTODY", "ADJUSTMENTS", "RETURNS");

    private final JdbcClient jdbc;
    private final AuthorizationService authorization;
    private final BusinessAuditService audit;

    public ProductWarehouseMappingService(JdbcClient jdbc, AuthorizationService authorization, BusinessAuditService audit) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.audit = audit;
    }

    @Transactional
    public MappingResponse create(Jwt principal, CreateMapping command) {
        if (command == null) throw new IllegalArgumentException("Mapping fields are required.");
        String reason = reason(command.reason());
        Actor preflight = preflightWrite(principal);
        lockCatalogueAndProduct(command.productId());
        lockWarehouseLifecycle(command.warehouseId());
        Actor actor = confirmScopedWrite(principal, command.warehouseId(), preflight);
        ProductState product = product(command.productId());
        WarehouseState warehouse = warehouse(command.warehouseId());
        if ("CLOSED".equals(warehouse.lifecycle())) throw conflict("A closed warehouse cannot receive product mappings.");
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    INSERT INTO product_warehouse_mappings(id,product_id,warehouse_id,lifecycle_status,lifecycle_reason,created_by,updated_by)
                    VALUES(?,?,?,'RESTRICTED',?,?,?)
                    """).params(bytes(id), bytes(command.productId()), bytes(command.warehouseId()), reason,
                    bytes(actor.employeeId()), bytes(actor.employeeId())).update();
        } catch (DataIntegrityViolationException duplicate) {
            throw conflict("A product mapping already exists for this warehouse or a referenced record is invalid.");
        }
        MappingState mapping = lockMapping(id);
        record(actor, mapping, "MAPPING_CREATED", null, values(mapping), reason);
        return response(id);
    }

    @Transactional
    public MappingResponse get(Jwt principal, UUID id) {
        MappingState mapping = readMapping(id);
        requireRead(principal, mapping.warehouseId());
        return response(id);
    }

    @Transactional
    public MappingPage search(Jwt principal, UUID warehouseId, UUID productId, String lifecycleStatus,
                              String search, Integer page, Integer size) {
        boolean administrator = authorization.hasSuperAdminGlobal(principal);
        if (!administrator) {
            authorization.requireActiveEmployee(principal);
            if (warehouseId != null) requireRead(principal, warehouseId);
        }
        int p = page == null ? 0 : page;
        int n = size == null ? 25 : size;
        if (p < 0 || n < 1 || n > MAX_PAGE_SIZE) throw new IllegalArgumentException("Page must be non-negative and size must be from 1 to 100.");
        String status = lifecycleStatus == null ? null : oneOf(lifecycleStatus, List.of("ENABLED", "RESTRICTED", "DISABLED"), "Lifecycle status");
        if (search != null && search.length() > 200) throw new IllegalArgumentException("Search text must not exceed 200 characters.");
        StringBuilder where = new StringBuilder(" FROM product_warehouse_mappings m JOIN products p ON p.id=m.product_id JOIN warehouses w ON w.id=m.warehouse_id WHERE 1=1");
        Map<String, Object> args = new LinkedHashMap<>();
        if (!administrator && warehouseId == null) {
            where.append(" AND EXISTS (SELECT 1 FROM employee_warehouse_assignments a JOIN employee_role_assignments r ON r.employee_id=a.employee_id AND r.warehouse_assignment_id=a.id AND r.warehouse_id=a.warehouse_id WHERE a.warehouse_id=m.warehouse_id AND a.employee_id=:actor AND a.active_marker=1 AND r.active_marker=1 AND r.role_code IN ('INVENTORY_MANAGER','AUDITOR'))");
            args.put("actor", bytes(actorId(principal)));
        }
        if (warehouseId != null) { where.append(" AND m.warehouse_id=:warehouse"); args.put("warehouse", bytes(warehouseId)); }
        if (productId != null) { where.append(" AND m.product_id=:product"); args.put("product", bytes(productId)); }
        if (status != null) { where.append(" AND m.lifecycle_status=:status"); args.put("status", status); }
        if (search != null && !search.isBlank()) {
            where.append(" AND (LOWER(p.sku) LIKE :search ESCAPE '!' OR LOWER(p.product_name) LIKE :search ESCAPE '!' OR LOWER(w.warehouse_code) LIKE :search ESCAPE '!' OR LOWER(w.name) LIKE :search ESCAPE '!')");
            args.put("search", "%" + search.strip().toLowerCase(Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        long total = jdbc.sql("SELECT COUNT(*)" + where).params(args).query(Long.class).single();
        args.put("limit", n);
        args.put("offset", (long) p * n);
        List<UUID> ids = jdbc.sql("SELECT m.id" + where + " ORDER BY p.sku,w.warehouse_code,m.id LIMIT :limit OFFSET :offset")
                .params(args).query((rs, row) -> uuid(rs.getBytes(1))).list();
        List<MappingResponse> rows = ids.stream().map(this::response).toList();
        return new MappingPage(rows, p, n, total);
    }

    @Transactional
    public MappingResponse enable(Jwt principal, UUID id, VersionedReason command) {
        return transition(principal, id, command, "ENABLED");
    }

    @Transactional
    public MappingResponse restrict(Jwt principal, UUID id, VersionedReason command) {
        return transition(principal, id, command, "RESTRICTED");
    }

    @Transactional
    public MappingResponse disable(Jwt principal, UUID id, VersionedReason command) {
        if (command == null) throw new IllegalArgumentException("Lifecycle change fields are required.");
        String why = reason(command.reason());
        Actor preflight = preflightWrite(principal);
        MappingState existing = readMapping(id);
        lockCatalogueAndProduct(existing.productId());
        lockWarehouseLifecycle(existing.warehouseId());
        Actor actor = confirmScopedWrite(principal, existing.warehouseId(), preflight);
        MappingState mapping = lockMapping(id);
        requireVersion(mapping, command.expectedVersion());
        if (mapping.status().equals("DISABLED")) throw conflict("Mapping is already disabled.");
        requireZeroPhysicalStock(mapping.id());
        Map<String, Object> before = values(mapping);
        updateLifecycle(mapping, "DISABLED", why, actor.employeeId());
        MappingState afterState = lockMapping(id);
        record(actor, afterState, "MAPPING_DISABLED", before, values(afterState), why);
        return response(id);
    }

    @Transactional
    public MappingResponse reopenForCorrection(Jwt principal, UUID id, VersionedReason command) {
        if (command == null) throw new IllegalArgumentException("Correction fields are required.");
        String why = reason(command.reason());
        Actor preflight = preflightWrite(principal);
        MappingState existing = readMapping(id);
        lockCatalogueAndProduct(existing.productId());
        lockWarehouseLifecycle(existing.warehouseId());
        Actor actor = confirmScopedWrite(principal, existing.warehouseId(), preflight);
        MappingState mapping = lockMapping(id);
        requireVersion(mapping, command.expectedVersion());
        if (!mapping.status().equals("DISABLED")) throw conflict("Only disabled mappings can be reopened for correction.");
        requireZeroPhysicalStock(mapping.id());
        Map<String, Object> before = values(mapping);
        updateLifecycle(mapping, "RESTRICTED", why, actor.employeeId());
        MappingState afterState = lockMapping(id);
        record(actor, afterState, "MAPPING_REOPENED_FOR_CORRECTION", before, values(afterState), why);
        return response(id);
    }

    @Transactional
    public MappingResponse updateThresholds(Jwt principal, UUID id, ThresholdCommand command) {
        if (command == null) throw new IllegalArgumentException("Threshold fields are required.");
        String why = reason(command.reason());
        Actor preflight = preflightWrite(principal);
        MappingState existing = readMapping(id);
        lockCatalogueAndProduct(existing.productId());
        lockWarehouseLifecycle(existing.warehouseId());
        Actor actor = confirmScopedWrite(principal, existing.warehouseId(), preflight);
        MappingState mapping = lockMapping(id);
        requireVersion(mapping, command.expectedVersion());
        if (mapping.status().equals("DISABLED")) throw conflict("Disabled mappings require correction-only reopening before threshold changes.");
        ProductState product = product(mapping.productId());
        UnitRow unit = unit(product.baseUnitCode());
        BigDecimal low = threshold(command.lowStockThreshold(), unit.classification(), "Low-stock threshold");
        BigDecimal reorder = threshold(command.reorderThreshold(), unit.classification(), "Reorder threshold");
        if (low != null && reorder != null && low.compareTo(reorder) > 0)
            throw new IllegalArgumentException("Low-stock threshold cannot exceed reorder threshold.");
        Map<String, Object> before = values(mapping);
        int changed = jdbc.sql("UPDATE product_warehouse_mappings SET low_stock_threshold=?,reorder_threshold=?,updated_by=?,updated_at=CURRENT_TIMESTAMP(6),version=version+1 WHERE id=? AND version=?")
                .params(low, reorder, bytes(actor.employeeId()), bytes(id), command.expectedVersion()).update();
        if (changed != 1) throw conflict("Mapping changed by another request; reload and retry.");
        MappingState afterState = lockMapping(id);
        record(actor, afterState, "THRESHOLDS_CHANGED", before, values(afterState), why);
        return response(id);
    }

    @Transactional
    public EligibilityResponse evaluate(Jwt principal, UUID id, String operation) {
        MappingState mapping = readMapping(id);
        requireRead(principal, mapping.warehouseId());
        String op = oneOf(operation, concat(NEW_OPERATIONS, UNIMPLEMENTED_OPERATIONS), "Operation");
        ProductState product = product(mapping.productId());
        WarehouseState warehouse = warehouse(mapping.warehouseId());
        boolean ordinaryNew = NEW_OPERATIONS.contains(op);
        String operationClass = ordinaryNew ? "NEW_COMMITMENT" : switch (op) {
            case "PHYSICAL_RECEIPT", "PHYSICAL_DISPATCH" -> "PHYSICAL_MOVEMENT";
            case "EXISTING_COMMITMENT" -> "EXISTING_COMMITMENT_COMPLETION";
            case "OUTGOING_CLEARANCE" -> "OUTGOING_CLEARANCE";
            case "RECONCILIATION" -> "RECONCILIATION";
            default -> "CORRECTION";
        };
        List<Blocker> configured = new ArrayList<>();
        if (!product.lifecycle().equals("ACTIVE")) configured.add(new Blocker("PRODUCT_NOT_ACTIVE", product.lifecycle(), "Product lifecycle must be ACTIVE."));
        if (ordinaryNew && !mapping.status().equals("ENABLED")) configured.add(new Blocker("MAPPING_NOT_ENABLED", mapping.status(), "New commitments require an ENABLED mapping."));
        if (!ordinaryNew && mapping.status().equals("DISABLED")) configured.add(new Blocker("MAPPING_DISABLED", mapping.status(), "Disabled mappings require authorized correction-only reopening before controlled workflows can be considered."));
        if (warehouse.lifecycle().equals("DRAFT")) configured.add(new Blocker("WAREHOUSE_DRAFT", warehouse.lifecycle(), "Draft warehouses do not permit operational work."));
        if (warehouse.lifecycle().equals("CLOSED")) configured.add(new Blocker("WAREHOUSE_CLOSED", warehouse.lifecycle(), "Closed warehouses do not permit operational work."));
        if (ordinaryNew && warehouse.lifecycle().equals("CLOSING")) configured.add(new Blocker("WAREHOUSE_CLOSING", warehouse.lifecycle(), "Closing warehouses block ordinary new commitments."));
        if (ordinaryNew && warehouse.lifecycle().equals("SUSPENDED")) configured.add(new Blocker("WAREHOUSE_SUSPENDED", warehouse.suspensionCategory(), "Suspended warehouses block ordinary new commitments."));
        boolean physical = List.of("PHYSICAL_RECEIPT", "PHYSICAL_DISPATCH").contains(op);
        if (physical && ("SAFETY".equals(warehouse.suspensionCategory()) || "SAFETY".equals(warehouse.safetyRestriction())))
            configured.add(new Blocker("SAFETY_RESTRICTION", "SAFETY", "Safety restrictions block physical receipt, dispatch, and transfer movement."));
        String control = ordinaryNew ? switch (op) {
            case "PROCUREMENT" -> warehouse.allowProcurement() ? null : "PROCUREMENT_CONTROL_DISABLED";
            case "SALES_ORDER" -> warehouse.allowSales() ? null : "SALES_CONTROL_DISABLED";
            case "INCOMING_TRANSFER" -> warehouse.allowIncoming() ? null : "INCOMING_TRANSFER_CONTROL_DISABLED";
            case "OUTGOING_TRANSFER" -> warehouse.allowOutgoing() ? null : "OUTGOING_TRANSFER_CONTROL_DISABLED";
            default -> null;
        } : null;
        if (control != null) configured.add(new Blocker(control, op, "The corresponding warehouse operational control is disabled."));
        boolean configurationEligible = configured.isEmpty();
        List<Blocker> blockers = new ArrayList<>(configured);
        if (NEW_OPERATIONS.contains(op)) {
            blockers.add(new Blocker("OPERATION_WORKFLOW_NOT_IMPLEMENTED", op,
                    "The operation posting workflow is not implemented in Batch 2.7."));
        } else {
            blockers.add(new Blocker("CONTROLLED_WORKFLOW_NOT_IMPLEMENTED", op,
                    "Completion, clearance, reconciliation, and correction workflows are not implemented in Batch 2.7."));
        }
        return new EligibilityResponse(id, op, operationClass, mapping.status(), warehouse.lifecycle(), warehouse.suspensionCategory(),
                new OperationalControls(warehouse.allowProcurement(), warehouse.allowSales(), warehouse.allowIncoming(), warehouse.allowOutgoing()),
                configurationEligible, false, false, blockers, FUTURE_DEPENDENCIES);
    }

    /** Called by product lifecycle orchestration while its hierarchy and product locks are held. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void prepareProductArchival(UUID productId, UUID actorId, String authorizationContext, String reason) {
        List<MappingState> mappings = jdbc.sql("SELECT id,product_id,warehouse_id,lifecycle_status,lifecycle_reason,low_stock_threshold,reorder_threshold,version,created_at,updated_at,created_by,updated_by FROM product_warehouse_mappings WHERE product_id=? ORDER BY id FOR UPDATE")
                .param(bytes(productId)).query(ProductWarehouseMappingService::mappingRow).list();
        for (MappingState mapping : mappings) {
            requireZeroPhysicalStock(mapping.id());
            if (mapping.status().equals("ENABLED")) {
                Map<String, Object> before = values(mapping);
                updateLifecycle(mapping, "RESTRICTED", reason(reason), actorId);
                MappingState after = lockMapping(mapping.id());
                record(new Actor(actorId, authorizationContext), after, "PRODUCT_ARCHIVAL_RESTRICTED_MAPPING", before, values(after), reason);
            }
        }
    }

    /** Warehouse closure may proceed only after all retained mappings are disabled and stock is zero. */
    @Transactional(readOnly = true)
    public List<String> warehouseClosureBlockers(UUID warehouseId) {
        List<String> blockers = new ArrayList<>();
        if (jdbc.sql("SELECT COUNT(*) FROM product_warehouse_mappings WHERE warehouse_id=? AND lifecycle_status<>'DISABLED'")
                .param(bytes(warehouseId)).query(Long.class).single() > 0) blockers.add("PRODUCT_MAPPINGS_NOT_DISABLED");
        if (jdbc.sql("SELECT COUNT(*) FROM inventory_balances b JOIN product_warehouse_mappings m ON m.id=b.mapping_id WHERE m.warehouse_id=? AND b.physical_quantity<>0")
                .param(bytes(warehouseId)).query(Long.class).single() > 0) blockers.add("WAREHOUSE_HAS_PHYSICAL_STOCK");
        return List.copyOf(blockers);
    }

    private MappingResponse transition(Jwt principal, UUID id, VersionedReason command, String target) {
        if (command == null) throw new IllegalArgumentException("Lifecycle change fields are required.");
        String why = reason(command.reason());
        Actor preflight = preflightWrite(principal);
        MappingState existing = readMapping(id);
        lockCatalogueAndProduct(existing.productId());
        lockWarehouseLifecycle(existing.warehouseId());
        Actor actor = confirmScopedWrite(principal, existing.warehouseId(), preflight);
        MappingState mapping = lockMapping(id);
        requireVersion(mapping, command.expectedVersion());
        if (target.equals("ENABLED")) {
            if (!mapping.status().equals("RESTRICTED")) throw conflict("Only restricted mappings can be enabled; disabled mappings require correction-only reopening.");
            ProductState product = product(mapping.productId());
            WarehouseState warehouse = warehouse(mapping.warehouseId());
            List<Blocker> blockers = ordinaryConfigurationBlockers(mapping, product, warehouse, null);
            if (!blockers.isEmpty()) throw conflict("Mapping cannot be enabled while product or warehouse eligibility blockers remain: " + blockers.stream().map(Blocker::code).toList());
            boolean balanceExists = jdbc.sql("SELECT EXISTS(SELECT 1 FROM inventory_balances WHERE mapping_id=?)")
                    .param(bytes(mapping.id())).query(Boolean.class).single();
            if (!balanceExists) {
                jdbc.sql("INSERT INTO inventory_balances(id,mapping_id) VALUES(?,?)")
                        .params(bytes(UUID.randomUUID()), bytes(mapping.id())).update();
            }
        } else if (target.equals("RESTRICTED")) {
            if (!mapping.status().equals("ENABLED")) throw conflict("Only enabled mappings can be restricted through the ordinary lifecycle operation.");
        }
        Map<String, Object> before = values(mapping);
        updateLifecycle(mapping, target, why, actor.employeeId());
        MappingState afterState = lockMapping(id);
        record(actor, afterState, "MAPPING_" + target, before, values(afterState), why);
        return response(id);
    }

    private List<Blocker> ordinaryConfigurationBlockers(MappingState mapping, ProductState product, WarehouseState warehouse, String operation) {
        List<Blocker> blockers = new ArrayList<>();
        if (!product.lifecycle().equals("ACTIVE")) blockers.add(new Blocker("PRODUCT_NOT_ACTIVE", product.lifecycle(), "Product lifecycle must be ACTIVE."));
        if (!warehouse.lifecycle().equals("ACTIVE")) blockers.add(new Blocker("WAREHOUSE_NOT_ACTIVE", warehouse.lifecycle(), "Warehouse lifecycle must be ACTIVE."));
        if (warehouse.suspensionCategory() != null) blockers.add(new Blocker("WAREHOUSE_SUSPENSION", warehouse.suspensionCategory(), "Suspended warehouses cannot accept ordinary new commitments."));
        if ("SAFETY".equals(warehouse.safetyRestriction())) blockers.add(new Blocker("SAFETY_RESTRICTION", "SAFETY", "Safety restrictions block physical operations."));
        if (operation != null) {
            Boolean allowed = switch (operation) {
                case "PROCUREMENT" -> warehouse.allowProcurement();
                case "SALES_ORDER" -> warehouse.allowSales();
                case "INCOMING_TRANSFER" -> warehouse.allowIncoming();
                case "OUTGOING_TRANSFER" -> warehouse.allowOutgoing();
                default -> true;
            };
            if (!allowed) blockers.add(new Blocker("WAREHOUSE_OPERATION_DISABLED", operation, "The corresponding warehouse operational control is disabled."));
        }
        return blockers;
    }

    private void lockCatalogueAndProduct(UUID productId) {
        jdbc.sql("SELECT guard_id FROM category_hierarchy_guard WHERE guard_id=1 FOR UPDATE").query(Integer.class).single();
        jdbc.sql("SELECT id FROM categories ORDER BY id FOR UPDATE").query(byte[].class).list();
        jdbc.sql("SELECT id FROM products WHERE id=? FOR UPDATE").param(bytes(productId)).query(byte[].class)
                .optional().orElseThrow(ProductWarehouseMappingService::productNotFound);
    }

    private void lockWarehouseLifecycle(UUID warehouseId) {
        jdbc.sql("SELECT lock_version FROM warehouse_organization_lock WHERE lock_key='LIFECYCLE' FOR UPDATE").query(Long.class).single();
        warehouse(warehouseId, true);
    }

    private Actor preflightWrite(Jwt principal) {
        if (authorization.hasSuperAdminGlobal(principal)) {
            UUID actor = authorization.requireSuperAdminGlobal(principal);
            return new Actor(actor, "SUPER_ADMIN:GLOBAL");
        }
        return new Actor(actorId(principal), "WAREHOUSE:INVENTORY_MANAGER");
    }

    private Actor confirmScopedWrite(Jwt principal, UUID warehouseId, Actor preflight) {
        if (preflight.authorizationContext().equals("SUPER_ADMIN:GLOBAL")) return preflight;
        UUID actor = authorization.requireWarehouseInventoryManagerWrite(principal, warehouseId);
        return new Actor(actor, preflight.authorizationContext());
    }

    private void requireRead(Jwt principal, UUID warehouseId) {
        if (!authorization.canReadWarehouse(principal, warehouseId)) throw notFound();
    }

    private ProductState product(UUID id) {
        return jdbc.sql("SELECT lifecycle_status,base_unit_code FROM products WHERE id=?").param(bytes(id))
                .query((rs, row) -> new ProductState(rs.getString(1), rs.getString(2))).optional().orElseThrow(ProductWarehouseMappingService::productNotFound);
    }

    private WarehouseState warehouse(UUID id) { return warehouse(id, false); }
    private WarehouseState warehouse(UUID id, boolean forUpdate) {
        String suffix = forUpdate ? " FOR UPDATE" : "";
        return jdbc.sql("SELECT lifecycle_status,suspension_category,safety_restriction,allow_new_procurement,allow_new_sales_orders,allow_incoming_transfers,allow_outgoing_transfers FROM warehouses WHERE id=?" + suffix)
                .param(bytes(id)).query((rs, row) -> new WarehouseState(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getBoolean(4), rs.getBoolean(5), rs.getBoolean(6), rs.getBoolean(7)))
                .optional().orElseThrow(ProductWarehouseMappingService::warehouseNotFound);
    }

    private UnitRow unit(String baseUnitCode) {
        if (baseUnitCode == null) throw conflict("Product must have a configured base unit before thresholds can be set.");
        return jdbc.sql("SELECT quantity_classification FROM units_of_measure WHERE unit_code=?").param(baseUnitCode)
                .query((rs, row) -> new UnitRow(QuantityClassification.valueOf(rs.getString(1))))
                .optional().orElseThrow(() -> conflict("Product base unit is unavailable."));
    }

    private MappingState readMapping(UUID id) {
        if (id == null) throw notFound();
        return jdbc.sql("SELECT id,product_id,warehouse_id,lifecycle_status,lifecycle_reason,low_stock_threshold,reorder_threshold,version,created_at,updated_at,created_by,updated_by FROM product_warehouse_mappings WHERE id=?")
                .param(bytes(id)).query(ProductWarehouseMappingService::mappingRow).optional().orElseThrow(ProductWarehouseMappingService::notFound);
    }

    private MappingState lockMapping(UUID id) {
        return jdbc.sql("SELECT id,product_id,warehouse_id,lifecycle_status,lifecycle_reason,low_stock_threshold,reorder_threshold,version,created_at,updated_at,created_by,updated_by FROM product_warehouse_mappings WHERE id=? FOR UPDATE")
                .param(bytes(id)).query(ProductWarehouseMappingService::mappingRow).optional().orElseThrow(ProductWarehouseMappingService::notFound);
    }

    private static MappingState mappingRow(ResultSet rs, int row) throws SQLException {
        Timestamp created = rs.getTimestamp("created_at"), updated = rs.getTimestamp("updated_at");
        return new MappingState(uuid(rs.getBytes("id")), uuid(rs.getBytes("product_id")), uuid(rs.getBytes("warehouse_id")),
                rs.getString("lifecycle_status"), rs.getString("lifecycle_reason"), rs.getBigDecimal("low_stock_threshold"),
                rs.getBigDecimal("reorder_threshold"), rs.getLong("version"), created == null ? null : created.toInstant(),
                updated == null ? null : updated.toInstant(), uuid(rs.getBytes("created_by")), uuid(rs.getBytes("updated_by")));
    }

    private MappingResponse response(UUID id) {
        return jdbc.sql("""
                SELECT m.id,m.product_id,m.warehouse_id,m.lifecycle_status,m.lifecycle_reason,m.low_stock_threshold,m.reorder_threshold,
                       b.physical_quantity,m.created_at,m.updated_at,m.version
                FROM product_warehouse_mappings m LEFT JOIN inventory_balances b ON b.mapping_id=m.id WHERE m.id=?
                """).param(bytes(id)).query((rs, row) -> new MappingResponse(uuid(rs.getBytes(1)), uuid(rs.getBytes(2)), uuid(rs.getBytes(3)),
                rs.getString(4), rs.getString(5), decimalString(rs.getBigDecimal(6)), decimalString(rs.getBigDecimal(7)),
                decimalString(rs.getBigDecimal(8)), rs.getTimestamp(9).toInstant(), rs.getTimestamp(10).toInstant(), rs.getLong(11)))
                .optional().orElseThrow(ProductWarehouseMappingService::notFound);
    }

    private Map<String, Object> values(MappingState mapping) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("productId", mapping.productId().toString());
        values.put("warehouseId", mapping.warehouseId().toString());
        values.put("lifecycleStatus", mapping.status());
        values.put("lifecycleReason", mapping.reason());
        values.put("lowStockThreshold", decimalString(mapping.lowThreshold()));
        values.put("reorderThreshold", decimalString(mapping.reorderThreshold()));
        values.put("version", mapping.version());
        return values;
    }

    private void record(Actor actor, MappingState mapping, String action, Map<String, ?> before, Map<String, ?> after, String why) {
        audit.recordProductWarehouseMappingChange(actor.employeeId(), actor.authorizationContext(), mapping.id(), action, before, after, why);
    }

    private void updateLifecycle(MappingState mapping, String target, String why, UUID actor) {
        int changed = jdbc.sql("UPDATE product_warehouse_mappings SET lifecycle_status=?,lifecycle_reason=?,updated_by=?,updated_at=CURRENT_TIMESTAMP(6),version=version+1 WHERE id=? AND version=?")
                .params(target, why, bytes(actor), bytes(mapping.id()), mapping.version()).update();
        if (changed != 1) throw conflict("Mapping changed by another request; reload and retry.");
    }

    private void requireVersion(MappingState mapping, Long expected) {
        if (expected == null || !expected.equals(mapping.version())) throw conflict("Mapping changed by another request; reload and retry.");
    }

    private void requireZeroPhysicalStock(UUID mappingId) {
        BigDecimal quantity = jdbc.sql("SELECT physical_quantity FROM inventory_balances WHERE mapping_id=? FOR UPDATE").param(bytes(mappingId))
                .query(BigDecimal.class).optional().orElse(BigDecimal.ZERO);
        if (quantity.signum() != 0) throw conflict("Mapping cannot be disabled while it has non-zero physical stock.");
    }

    private static BigDecimal threshold(String text, QuantityClassification classification, String label) {
        if (text == null) return null;
        if (!text.matches("(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?")) throw new IllegalArgumentException(label + " must be an exact non-negative decimal string.");
        BigDecimal value = new BigDecimal(text);
        BigDecimal normalized = value.stripTrailingZeros();
        if (value.signum() < 0 || value.scale() > 6 || normalized.precision() > 19 || normalized.precision() - normalized.scale() > 13)
            throw new IllegalArgumentException(label + " must fit nonnegative DECIMAL(19,6) without rounding.");
        QuantityRules.requireValid(value, classification);
        return value.setScale(6);
    }

    private static String reason(String reason) {
        if (reason == null || reason.isBlank() || reason.strip().length() > 1000)
            throw new IllegalArgumentException("A meaningful reason up to 1000 characters is required.");
        return reason.strip();
    }

    private static String oneOf(String value, List<String> allowed, String name) {
        if (value == null) throw new IllegalArgumentException(name + " is required.");
        String normalized = value.strip().toUpperCase(Locale.ROOT);
        if (!allowed.contains(normalized)) throw new IllegalArgumentException(name + " is unsupported.");
        return normalized;
    }

    private static List<String> concat(List<String> left, List<String> right) {
        List<String> values = new ArrayList<>(left);
        values.addAll(right);
        return values;
    }

    private static UUID actorId(Jwt principal) {
        try { return UUID.fromString(principal.getSubject()); }
        catch (RuntimeException malformed) { throw new org.springframework.security.access.AccessDeniedException("Mapping action is not authorized."); }
    }

    private static String decimalString(BigDecimal value) { return value == null ? null : value.setScale(6).toPlainString(); }
    private static byte[] bytes(UUID value) { return value == null ? null : ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array(); }
    private static UUID uuid(byte[] value) { if (value == null) return null; ByteBuffer buffer = ByteBuffer.wrap(value); return new UUID(buffer.getLong(), buffer.getLong()); }
    private static ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "Product-warehouse mapping was not found."); }
    private static ResponseStatusException productNotFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "Product was not found."); }
    private static ResponseStatusException warehouseNotFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "Warehouse was not found."); }
    private static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT, message); }

    public record CreateMapping(UUID productId, UUID warehouseId, String reason) { }
    public record VersionedReason(Long expectedVersion, String reason) { }
    public record ThresholdCommand(String lowStockThreshold, String reorderThreshold, Long expectedVersion, String reason) { }
    public record MappingResponse(UUID id, UUID productId, UUID warehouseId, String lifecycleStatus, String lifecycleReason,
                                  String lowStockThreshold, String reorderThreshold, String onHandQuantity,
                                  Instant createdAt, Instant updatedAt, Long version) { }
    public record MappingPage(List<MappingResponse> content, int page, int size, long totalElements) { }
    public record Blocker(String code, String subject, String detail) { }
    public record OperationalControls(boolean allowNewProcurement, boolean allowNewSalesOrders,
                                      boolean allowIncomingTransfers, boolean allowOutgoingTransfers) { }
    public record EligibilityResponse(UUID mappingId, String operation, String operationClass, String mappingLifecycle, String warehouseLifecycle,
                                     String suspensionCategory, OperationalControls configuredControls,
                                     boolean configurationEligible, boolean executionAvailable,
                                     boolean eligible, List<Blocker> blockers, List<String> deferredDependencies) { }
    private record Actor(UUID employeeId, String authorizationContext) { }
    private record ProductState(String lifecycle, String baseUnitCode) { }
    private record WarehouseState(String lifecycle, String suspensionCategory, String safetyRestriction,
                                  boolean allowProcurement, boolean allowSales, boolean allowIncoming, boolean allowOutgoing) { }
    private record UnitRow(QuantityClassification classification) { }
    private record MappingState(UUID id, UUID productId, UUID warehouseId, String status, String reason,
                                BigDecimal lowThreshold, BigDecimal reorderThreshold, long version,
                                Instant createdAt, Instant updatedAt, UUID createdBy, UUID updatedBy) { }
}
