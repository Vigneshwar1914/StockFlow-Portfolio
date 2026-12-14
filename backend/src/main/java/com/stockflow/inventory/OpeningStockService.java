package com.stockflow.inventory;

import com.stockflow.auth.AuthenticationSessionService;
import com.stockflow.employee.AuthorizationService;
import com.stockflow.platform.audit.BusinessAuditService;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Maker-checker opening stock flow; approval, posting, valuation and audit share one transaction. */
@Service
public class OpeningStockService {
    private static final Duration REAUTH_WINDOW = Duration.ofMinutes(5);
    private final JdbcClient jdbc;
    private final AuthorizationService authorization;
    private final AuthenticationSessionService sessions;
    private final InventoryPostingService posting;
    private final BusinessAuditService audit;
    private final Clock clock;

    public OpeningStockService(JdbcClient jdbc, AuthorizationService authorization, AuthenticationSessionService sessions,
                               InventoryPostingService posting, BusinessAuditService audit, Clock clock) {
        this.jdbc=jdbc; this.authorization=authorization; this.sessions=sessions;
        this.posting=posting; this.audit=audit; this.clock=clock;
    }

    @Transactional
    public EntryResponse request(Jwt principal, Request command) {
        validate(command);
        UUID maker=authorization.requireWarehouseInventoryManagerWrite(principal,command.warehouseId());
        Entry prior=jdbc.sql("SELECT id,mapping_id,warehouse_id,status,quantity,unit_cost,expected_balance_version,idempotency_key,source_document_id,stock_movement_id,maker_employee_id,reviewer_employee_id,reason,decision_reason,correlation_id,created_at,decided_at,version FROM opening_stock_entries WHERE idempotency_key=?")
                .param(bytes(command.idempotencyKey())).query(OpeningStockService::entry).optional().orElse(null);
        if(prior!=null) {
            if(!prior.maker().equals(maker)||!prior.mapping().equals(command.mappingId())||!prior.warehouse().equals(command.warehouseId())
                    ||prior.quantity().compareTo(command.quantity())!=0||prior.unitCost().compareTo(command.unitCost())!=0
                    ||!prior.reason().equals(command.reason().strip())) throw conflict("Idempotency key was already used for a different opening stock request.");
            return response(prior,authorization.hasCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_READ));
        }
        MappingBalance balance=lockMapping(command.mappingId(),command.warehouseId());
        if(!balance.mappingStatus().equals("ENABLED")) throw conflict("Opening stock requires an enabled product-warehouse mapping.");
        if(balance.physical().signum()!=0||!balance.valuationStatus().equals("UNVALUED")) throw conflict("Opening stock requires an empty, unvalued balance.");
        if(balance.version()!=command.expectedBalanceVersion()) throw conflict("Inventory balance changed; reload and retry.");
        Integer active=jdbc.sql("SELECT COUNT(*) FROM opening_stock_entries WHERE mapping_id=? AND status IN ('PENDING','APPROVED')")
                .param(bytes(command.mappingId())).query(Integer.class).single();
        if(active>0) throw conflict("A pending or approved opening stock entry already exists for this mapping.");
        UUID id=UUID.randomUUID(), source=UUID.randomUUID(), correlation=UUID.randomUUID();
        Timestamp now=Timestamp.from(clock.instant());
        jdbc.sql("INSERT INTO inventory_source_documents(id,document_type,document_id) VALUES(?,'OPENING_STOCK',?)")
                .params(bytes(source),bytes(id)).update();
        jdbc.sql("INSERT INTO opening_stock_entries(id,mapping_id,warehouse_id,status,quantity,unit_cost,expected_balance_version,idempotency_key,source_document_id,maker_employee_id,reason,correlation_id,created_at) VALUES(?,?,?,'PENDING',?,?,?,?,?,?,?,?,?)")
                .params(bytes(id),bytes(command.mappingId()),bytes(command.warehouseId()),command.quantity(),command.unitCost(),
                        command.expectedBalanceVersion(),bytes(command.idempotencyKey()),bytes(source),bytes(maker),command.reason().strip(),bytes(correlation),now).update();
        audit.recordOpeningStockChange(maker,"WAREHOUSE:INVENTORY_MANAGER",id,"OPENING_STOCK_SUBMITTED",null,
                Map.of("mappingId",command.mappingId().toString(),"quantity",command.quantity().toPlainString(),
                        "unitCost",command.unitCost().toPlainString(),"status","PENDING"),command.reason().strip(),correlation);
        return response(read(id),authorization.hasCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_READ));
    }

    @Transactional
    public EntryResponse decide(Jwt principal, UUID id, Decision decision) {
        if(decision==null||decision.expectedVersion()<0||decision.reason()==null||decision.reason().isBlank()||decision.reason().strip().length()>1000)
            throw new IllegalArgumentException("A decision, expected version and reason up to 1000 characters are required.");
        UUID reviewer=recentSuperAdmin(principal);
        Entry entry=jdbc.sql("SELECT id,mapping_id,warehouse_id,status,quantity,unit_cost,expected_balance_version,idempotency_key,source_document_id,stock_movement_id,maker_employee_id,reviewer_employee_id,reason,decision_reason,correlation_id,created_at,decided_at,version FROM opening_stock_entries WHERE id=? FOR UPDATE")
                .param(bytes(id)).query(OpeningStockService::entry).optional().orElseThrow(OpeningStockService::notFound);
        if(!entry.status().equals("PENDING")||entry.version()!=decision.expectedVersion()) throw conflict("Opening stock request is stale or no longer pending.");
        if(reviewer.equals(entry.maker())) throw new AccessDeniedException("The requester cannot approve their own opening stock.");
        String outcome=decision.outcome()==null?"":decision.outcome().strip().toUpperCase(java.util.Locale.ROOT);
        if(!List.of("APPROVED","REJECTED").contains(outcome)) throw new IllegalArgumentException("Decision must be APPROVED or REJECTED.");
        UUID movementId=null;
        if(outcome.equals("APPROVED")) {
            var valuation=WeightedAverageCosting.receive(BigDecimal.ZERO.setScale(6),BigDecimal.ZERO.setScale(6),entry.quantity(),entry.unitCost());
            var posted=posting.post(principal,new InventoryPostingService.PostingCommand(entry.mapping(),entry.warehouse(),
                    entry.idempotency(),entry.source(),InventoryPostingService.MovementType.OPENING_STOCK,
                    entry.expectedBalanceVersion(),entry.quantity(),BigDecimal.ZERO,BigDecimal.ZERO,valuation.valueDelta(),
                    entry.correlation(),null,entry.reason()));
            movementId=posted.id();
        }
        Timestamp decided=Timestamp.from(clock.instant());
        jdbc.sql("UPDATE opening_stock_entries SET status=?,reviewer_employee_id=?,stock_movement_id=?,decision_reason=?,decided_at=?,version=version+1 WHERE id=? AND version=?")
                .params(outcome,bytes(reviewer),bytes(movementId),decision.reason().strip(),decided,bytes(id),entry.version()).update();
        Map<String,Object> after=new LinkedHashMap<>();after.put("status",outcome);after.put("reviewerId",reviewer.toString());
        after.put("stockMovementId",movementId==null?null:movementId.toString());after.put("decisionReason",decision.reason().strip());
        audit.recordOpeningStockChange(reviewer,"SUPER_ADMIN:GLOBAL",id,"OPENING_STOCK_"+outcome,
                Map.of("status","PENDING"),after,decision.reason().strip(),entry.correlation());
        return response(read(id),true);
    }

    @Transactional
    public EntryResponse get(Jwt principal,UUID id) {
        Entry entry=read(id);authorization.requireWarehouseRead(principal,entry.warehouse());
        return response(entry,authorization.hasCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_READ));
    }

    @Transactional
    public Page list(Jwt principal,UUID warehouseId,String status,int page,int size) {
        if(page<0||size<1||size>100) throw new IllegalArgumentException("page must be nonnegative and size must be between 1 and 100.");
        if(warehouseId==null) authorization.requireSuperAdminGlobal(principal);
        else authorization.requireWarehouseRead(principal,warehouseId);
        boolean seeCost=authorization.hasCapability(principal,AuthorizationService.GlobalCapability.PURCHASE_COST_READ);
        String normalized=status==null?null:status.strip().toUpperCase(java.util.Locale.ROOT);
        if(normalized!=null&&!List.of("PENDING","APPROVED","REJECTED").contains(normalized)) throw new IllegalArgumentException("Unknown opening stock status.");
        String where=" WHERE (? IS NULL OR warehouse_id=?) AND (? IS NULL OR status=?)";
        Integer total=jdbc.sql("SELECT COUNT(*) FROM opening_stock_entries"+where).params(warehouseId==null?null:bytes(warehouseId),warehouseId==null?null:bytes(warehouseId),normalized,normalized).query(Integer.class).single();
        List<EntryResponse> rows=jdbc.sql("SELECT id,mapping_id,warehouse_id,status,quantity,unit_cost,expected_balance_version,idempotency_key,source_document_id,stock_movement_id,maker_employee_id,reviewer_employee_id,reason,decision_reason,correlation_id,created_at,decided_at,version FROM opening_stock_entries"+where+" ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?")
                .params(warehouseId==null?null:bytes(warehouseId),warehouseId==null?null:bytes(warehouseId),normalized,normalized,size,Math.multiplyExact(page,size))
                .query(OpeningStockService::entry).list().stream().map(e->response(e,seeCost)).toList();
        return new Page(rows,page,size,total,(int)Math.ceil((double)total/size));
    }

    private MappingBalance lockMapping(UUID mapping,UUID warehouse) {
        return jdbc.sql("SELECT m.lifecycle_status,b.physical_quantity,b.valuation_status,b.version FROM product_warehouse_mappings m JOIN inventory_balances b ON b.mapping_id=m.id WHERE m.id=? AND m.warehouse_id=? FOR UPDATE")
                .params(bytes(mapping),bytes(warehouse)).query((rs,n)->new MappingBalance(rs.getString(1),rs.getBigDecimal(2),rs.getString(3),rs.getLong(4)))
                .optional().orElseThrow(OpeningStockService::notFound);
    }
    private Entry read(UUID id) {
        return jdbc.sql("SELECT id,mapping_id,warehouse_id,status,quantity,unit_cost,expected_balance_version,idempotency_key,source_document_id,stock_movement_id,maker_employee_id,reviewer_employee_id,reason,decision_reason,correlation_id,created_at,decided_at,version FROM opening_stock_entries WHERE id=?")
                .param(bytes(id)).query(OpeningStockService::entry).optional().orElseThrow(OpeningStockService::notFound);
    }
    private UUID recentSuperAdmin(Jwt principal) {
        UUID actor=authorization.requireSuperAdminGlobal(principal);Long version=principal.getClaim("authorization_version");UUID session;
        try { session=UUID.fromString(principal.getClaimAsString("sid")); } catch(RuntimeException malformed) { throw denied(); }
        if(version==null||!sessions.isRecentlyAuthenticated(session,actor,version,REAUTH_WINDOW)) throw denied();
        return actor;
    }
    private static void validate(Request c) {
        if(c==null||c.mappingId()==null||c.warehouseId()==null||c.idempotencyKey()==null||c.expectedBalanceVersion()<0
                ||c.quantity()==null||c.quantity().signum()<=0||c.quantity().scale()>6&&c.quantity().stripTrailingZeros().scale()>6
                ||c.quantity().compareTo(InventoryQuantities.MAX)>0||c.unitCost()==null||c.unitCost().signum()<0
                ||c.unitCost().scale()>6&&c.unitCost().stripTrailingZeros().scale()>6||c.unitCost().compareTo(InventoryQuantities.MAX)>0
                ||c.reason()==null||c.reason().isBlank()||c.reason().strip().length()>1000)
            throw new IllegalArgumentException("A valid mapping, warehouse, positive quantity, nonnegative unit cost, idempotency key, expected version and reason are required.");
    }
    private static Entry entry(java.sql.ResultSet rs,int n)throws java.sql.SQLException {
        Timestamp created=rs.getTimestamp("created_at"), decided=rs.getTimestamp("decided_at");
        return new Entry(uuid(rs.getBytes("id")),uuid(rs.getBytes("mapping_id")),uuid(rs.getBytes("warehouse_id")),rs.getString("status"),rs.getBigDecimal("quantity"),rs.getBigDecimal("unit_cost"),rs.getLong("expected_balance_version"),uuid(rs.getBytes("idempotency_key")),uuid(rs.getBytes("source_document_id")),uuid(rs.getBytes("stock_movement_id")),uuid(rs.getBytes("maker_employee_id")),uuid(rs.getBytes("reviewer_employee_id")),rs.getString("reason"),rs.getString("decision_reason"),uuid(rs.getBytes("correlation_id")),created.toInstant(),decided==null?null:decided.toInstant(),rs.getLong("version"));
    }
    private static EntryResponse response(Entry e,boolean seeCost) { return new EntryResponse(e.id(),e.mapping(),e.warehouse(),e.status(),e.quantity(),seeCost?e.unitCost():null,e.expectedBalanceVersion(),e.idempotency(),e.stockMovement(),e.maker(),e.reviewer(),e.reason(),e.decisionReason(),e.createdAt(),e.decidedAt(),e.version()); }
    private static byte[] bytes(UUID x) { return x==null?null:ByteBuffer.allocate(16).putLong(x.getMostSignificantBits()).putLong(x.getLeastSignificantBits()).array(); }
    private static UUID uuid(byte[] b) { if(b==null)return null;ByteBuffer x=ByteBuffer.wrap(b);return new UUID(x.getLong(),x.getLong()); }
    private static ResponseStatusException notFound(){return new ResponseStatusException(HttpStatus.NOT_FOUND,"Opening stock entry or enabled mapping was not found.");}
    private static ResponseStatusException conflict(String x){return new ResponseStatusException(HttpStatus.CONFLICT,x);}
    private static AccessDeniedException denied(){return new AccessDeniedException("The requested action is not authorized.");}

    public record Request(UUID mappingId,UUID warehouseId,BigDecimal quantity,BigDecimal unitCost,long expectedBalanceVersion,UUID idempotencyKey,String reason) { }
    public record Decision(String outcome,long expectedVersion,String reason) { }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EntryResponse(UUID id,UUID mappingId,UUID warehouseId,String status,BigDecimal quantity,BigDecimal unitCost,
                                long expectedBalanceVersion,UUID idempotencyKey,UUID stockMovementId,UUID makerId,UUID reviewerId,
                                String reason,String decisionReason,java.time.Instant createdAt,java.time.Instant decidedAt,long version) { }
    public record Page(List<EntryResponse> content,int page,int size,int totalElements,int totalPages) { }
    private record MappingBalance(String mappingStatus,BigDecimal physical,String valuationStatus,long version) { }
    private record Entry(UUID id,UUID mapping,UUID warehouse,String status,BigDecimal quantity,BigDecimal unitCost,long expectedBalanceVersion,
                         UUID idempotency,UUID source,UUID stockMovement,UUID maker,UUID reviewer,String reason,String decisionReason,
                         UUID correlation,java.time.Instant createdAt,java.time.Instant decidedAt,long version) { }
}
