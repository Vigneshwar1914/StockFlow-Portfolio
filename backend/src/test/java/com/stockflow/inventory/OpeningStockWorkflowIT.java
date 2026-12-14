package com.stockflow.inventory;

import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers=TestDatabaseGuard.class)
class OpeningStockWorkflowIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired ProductWarehouseMappingService mappings;
    @Autowired OpeningStockService openings;
    @Autowired InventoryQueryService queries;
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper json;
    @MockitoBean JwtDecoder jwtDecoder;

    @Test @Transactional
    void openingStockRequiresIndependentApprovalAndAtomicallySetsValuedSellableBalance() {
        Fixture f=fixture();
        var mapping=mappings.create(f.manager(),new ProductWarehouseMappingService.CreateMapping(f.product(),f.warehouse(),"Opening inventory fixture"));
        var enabled=mappings.enable(f.manager(),mapping.id(),new ProductWarehouseMappingService.VersionedReason(mapping.version(),"Enable opening stock fixture"));
        long balanceVersion=jdbc.queryForObject("SELECT version FROM inventory_balances WHERE mapping_id=?",Long.class,bytes(enabled.id()));
        UUID key=UUID.randomUUID();
        var pending=openings.request(f.manager(),new OpeningStockService.Request(enabled.id(),f.warehouse(),new BigDecimal("10"),new BigDecimal("2.50"),balanceVersion,key,"Approved starting stock"));
        assertThat(pending.status()).isEqualTo("PENDING");
        assertThat(pending.unitCost()).isNull();
        assertThat(openings.list(f.manager(),f.warehouse(),"PENDING",0,10).content()).singleElement()
                .satisfies(row->{assertThat(row.id()).isEqualTo(pending.id());assertThat(row.unitCost()).isNull();});
        assertThatThrownBy(()->openings.decide(f.manager(),pending.id(),new OpeningStockService.Decision("APPROVED",pending.version(),"Self approval")))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThatThrownBy(()->openings.request(f.manager(),new OpeningStockService.Request(enabled.id(),f.warehouse(),BigDecimal.ONE,BigDecimal.ONE,
                balanceVersion,UUID.randomUUID(),"Duplicate opening"))).isInstanceOf(ResponseStatusException.class);

        var approved=openings.decide(f.admin(),pending.id(),new OpeningStockService.Decision("APPROVED",pending.version(),"Independent approval"));
        assertThat(approved.status()).isEqualTo("APPROVED");
        assertThat(approved.stockMovementId()).isNotNull();
        BigDecimal sellable=jdbc.queryForObject("SELECT sellable_quantity FROM inventory_balances WHERE mapping_id=?",BigDecimal.class,bytes(enabled.id()));
        BigDecimal carrying=jdbc.queryForObject("SELECT carrying_value FROM inventory_balances WHERE mapping_id=?",BigDecimal.class,bytes(enabled.id()));
        assertThat(sellable).isEqualByComparingTo("10");
        assertThat(carrying).isEqualByComparingTo("25");
        assertThat(jdbc.queryForObject("SELECT movement_type FROM stock_movements WHERE id=?",String.class,bytes(approved.stockMovementId())))
                .isEqualTo("OPENING_STOCK");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='OPENING_STOCK' AND resource_id=?",Integer.class,bytes(pending.id())))
                .isEqualTo(2);

        var managerBalances=queries.balances(f.manager(),f.warehouse(),0,25);
        assertThat(managerBalances.content()).singleElement().satisfies(row->{
            assertThat(row.sellableQuantity()).isEqualByComparingTo("10");
            assertThat(row.availableQuantity()).isEqualByComparingTo("10");
            assertThat(row.availabilityBasis()).isEqualTo("SELLABLE_MINUS_ACTIVE_RESERVATIONS");
            assertThat(row.productName()).startsWith("Opening product ");
            assertThat(row.productSku()).startsWith("OS-");
            assertThat(row.baseUnitCode()).isEqualTo("KG");
            assertThat(row.carryingValue()).isNull();
        });
        assertThat(queries.movements(f.manager(),f.warehouse(),enabled.id(),0,25).content()).singleElement().satisfies(row->{
            assertThat(row.productName()).startsWith("Opening product ");
            assertThat(row.productSku()).startsWith("OS-");
            assertThat(row.baseUnitCode()).isEqualTo("KG");
        });
        var adminBalances=queries.balances(f.admin(),f.warehouse(),0,25);
        assertThat(adminBalances.content()).singleElement().extracting(InventoryQueryService.Balance::carryingValue)
                .isEqualTo(new BigDecimal("25.000000"));
        assertThat(queries.movements(f.manager(),f.warehouse(),enabled.id(),0,25).content()).hasSize(1);
        assertThatThrownBy(()->openings.decide(f.admin(),pending.id(),new OpeningStockService.Decision("APPROVED",pending.version(),"Replay")))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test @Transactional
    void httpWorkflowIsBearerProtectedAndRedactsValuationByRole() throws Exception {
        Fixture f=fixture();
        var mapping=mappings.create(f.manager(),new ProductWarehouseMappingService.CreateMapping(f.product(),f.warehouse(),"Opening API fixture"));
        var enabled=mappings.enable(f.manager(),mapping.id(),new ProductWarehouseMappingService.VersionedReason(mapping.version(),"Enable opening API fixture"));
        mockMvc.perform(get("/api/inventory/balances").param("warehouseId",f.warehouse().toString())).andExpect(status().isUnauthorized());
        when(jwtDecoder.decode("opening-manager-token")).thenReturn(f.manager());
        when(jwtDecoder.decode("opening-admin-token")).thenReturn(f.admin());
        String body = """
                {"mappingId":"%s","warehouseId":"%s","quantity":"2","unitCost":"3.125","expectedBalanceVersion":0,"idempotencyKey":"%s","reason":"HTTP opening stock"}
                """.formatted(enabled.id(),f.warehouse(),UUID.randomUUID());
        var created=mockMvc.perform(post("/api/inventory/opening-stock").header("Authorization","Bearer opening-manager-token")
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated()).andReturn();
        OpeningStockService.EntryResponse entry=json.readValue(created.getResponse().getContentAsString(),OpeningStockService.EntryResponse.class);
        assertThat(entry.status()).isEqualTo("PENDING");
        assertThat(entry.unitCost()).isNull();
        mockMvc.perform(post("/api/inventory/opening-stock/{id}/approval-decisions",entry.id())
                        .header("Authorization","Bearer opening-admin-token").contentType("application/json")
                        .content("{\"outcome\":\"APPROVED\",\"expectedVersion\":0,\"reason\":\"HTTP independent approval\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/inventory/balances").param("warehouseId",f.warehouse().toString())
                        .header("Authorization","Bearer opening-manager-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].sellableQuantity").value(2))
                .andExpect(jsonPath("$.content[0].balanceVersion").value(1))
                .andExpect(jsonPath("$.content[0].productName").value(org.hamcrest.Matchers.startsWith("Opening product ")))
                .andExpect(jsonPath("$.content[0].productSku").value(org.hamcrest.Matchers.startsWith("OS-")))
                .andExpect(jsonPath("$.content[0].baseUnitCode").value("KG"))
                .andExpect(jsonPath("$.content[0].carryingValue").doesNotExist());
        mockMvc.perform(get("/api/inventory/balances").param("warehouseId",f.warehouse().toString())
                        .header("Authorization","Bearer opening-admin-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].carryingValue").value(6.25));
        mockMvc.perform(get("/api/inventory/movements").param("warehouseId",f.warehouse().toString())
                        .header("Authorization","Bearer opening-manager-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].movementType").value("OPENING_STOCK"))
                .andExpect(jsonPath("$.content[0].productName").value(org.hamcrest.Matchers.startsWith("Opening product ")))
                .andExpect(jsonPath("$.content[0].productSku").value(org.hamcrest.Matchers.startsWith("OS-")))
                .andExpect(jsonPath("$.content[0].baseUnitCode").value("KG"))
                .andExpect(jsonPath("$.content[0].carryingValueDelta").doesNotExist());
    }

    private Fixture fixture(){
        UUID admin=UUID.randomUUID(),adminSession=UUID.randomUUID(),manager=UUID.randomUUID(),managerSession=UUID.randomUUID();
        UUID assignment=UUID.randomUUID(),category=UUID.randomUUID(),product=UUID.randomUUID(),warehouse=UUID.randomUUID();
        String suffix=UUID.randomUUID().toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",bytes(admin),"OS-A-"+suffix,admin+"@opening.test","Opening reviewer");
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",bytes(UUID.randomUUID()),bytes(admin));
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR,CURRENT_TIMESTAMP(6))",bytes(adminSession),bytes(admin));
        jdbc.update("INSERT INTO warehouses(id,warehouse_code,name,warehouse_type,address_line_1,city,state,postal_code,lifecycle_status,ever_activated) VALUES(?,?,?,'BULK_STORAGE','1 Opening Road','Pune','Maharashtra','411001','ACTIVE',TRUE)",bytes(warehouse),"OS-"+suffix,"Opening warehouse "+suffix);
        jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",bytes(manager),"OS-M-"+suffix,manager+"@opening.test","Opening maker");
        jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",bytes(assignment),bytes(manager),bytes(warehouse));
        jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,'INVENTORY_MANAGER',?,?)",bytes(UUID.randomUUID()),bytes(manager),bytes(assignment),bytes(warehouse));
        jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR,CURRENT_TIMESTAMP(6))",bytes(managerSession),bytes(manager));
        jdbc.update("INSERT INTO categories(id,category_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",bytes(category),"OS-"+suffix,"Opening category "+suffix);
        jdbc.update("INSERT INTO products(id,sku,product_name,category_id,base_unit_code,lifecycle_status) VALUES(?,?,?,?,'KG','ACTIVE')",bytes(product),"OS-"+suffix,"Opening product "+suffix,bytes(category));
        return new Fixture(principal(admin,adminSession,"opening-admin"),principal(manager,managerSession,"opening-manager"),product,warehouse);
    }
    private static Jwt principal(UUID actor,UUID session,String token){return Jwt.withTokenValue(token).header("alg","RS256").subject(actor.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();}
    private static byte[] bytes(UUID id){return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();}
    private record Fixture(Jwt admin,Jwt manager,UUID product,UUID warehouse) { }
}
