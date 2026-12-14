package com.stockflow.sales;

import com.stockflow.inventory.ProductWarehouseMappingService;
import com.stockflow.inventory.InventoryQueryService;
import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest @ActiveProfiles("test") @ContextConfiguration(initializers=TestDatabaseGuard.class)
class SalesOrderFlowIT {
 @Autowired JdbcTemplate jdbc; @Autowired CustomerService customers; @Autowired SalesOrderService orders; @Autowired ProductWarehouseMappingService mappings; @Autowired InventoryQueryService inventoryQueries;

 @Test @Transactional void approvalReservationManualClearanceAndPartialDispatchStayAtomic(){
  UUID warehouse=UUID.randomUUID();String suffix=UUID.randomUUID().toString().substring(0,8).toUpperCase();
  jdbc.update("INSERT INTO warehouses(id,warehouse_code,name,warehouse_type,address_line_1,city,state,postal_code,lifecycle_status,ever_activated) VALUES(?,?,?,'BULK_STORAGE','1 Sales Road','Pune','Maharashtra','411001','ACTIVE',TRUE)",b(warehouse),"SO-"+suffix,"Sales warehouse "+suffix);
  Jwt sales=principal("SALES_MANAGER",null,true),inventory=principal("INVENTORY_MANAGER",warehouse,false),admin=principal("SUPER_ADMIN",null,false);
  UUID category=UUID.randomUUID(),product=UUID.randomUUID();jdbc.update("INSERT INTO categories(id,category_code,name,lifecycle_status) VALUES(?,?,?,'ACTIVE')",b(category),"SO-"+suffix,"Sales category "+suffix);
  jdbc.update("INSERT INTO products(id,sku,product_name,category_id,base_unit_code,lifecycle_status,standard_selling_price,tax_treatment,gst_rate,hsn_code) VALUES(?,?,?,?,'KG','ACTIVE',100,'TAXABLE',18,'1234')",b(product),"SO-"+suffix,"Sales product "+suffix,b(category));
  var mapping=mappings.create(inventory,new ProductWarehouseMappingService.CreateMapping(product,warehouse,"Sales workflow fixture"));var enabled=mappings.enable(inventory,mapping.id(),new ProductWarehouseMappingService.VersionedReason(mapping.version(),"Enable test product"));
  jdbc.update("UPDATE inventory_balances SET sellable_quantity=10,valuation_status='VALUED',carrying_value=100,next_posting_sequence=1 WHERE mapping_id=?",b(enabled.id()));
  var customer=customers.create(sales,input("Test customer "+suffix));var pendingCustomer=customers.submit(sales,customer.id(),customer.version());var activeCustomer=customers.decide(admin,customer.id(),pendingCustomer.version(),"APPROVED","Independent test approval");
  org.assertj.core.api.Assertions.assertThat(orders.customerOptions(sales,suffix,0,25).content()).extracting(SalesOrderService.CustomerOption::id).contains(activeCustomer.id());
  org.assertj.core.api.Assertions.assertThatThrownBy(()->orders.customerOptions(inventory,suffix,0,25)).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
  var draft=orders.create(sales,new SalesOrderService.Create(activeCustomer.id(),warehouse,UUID.randomUUID(),List.of(new SalesOrderService.LineInput(product,"KG",new BigDecimal("4"),new BigDecimal("10"))),"Sales test order"));
  assertThat(orders.list(sales,null,null,0,25).content()).filteredOn(o->o.id().equals(draft.id()))
      .singleElement().extracting(SalesOrderService.Order::warehouseCode,SalesOrderService.Order::warehouseName).containsExactly("SO-"+suffix,"Sales warehouse "+suffix);
  assertThat(orders.get(inventory,draft.id()).orderTotal()).isNull();
  assertThat(orders.get(sales,draft.id()).warehouseName()).isEqualTo("Sales warehouse "+suffix);
  var submitted=orders.submit(sales,draft.id(),draft.version(),"Reserve stock");assertThat(jdbc.queryForObject("SELECT SUM(reserved_quantity) FROM inventory_reservations WHERE sales_order_id=?",BigDecimal.class,b(draft.id()))).isEqualByComparingTo("4");
  assertThat(inventoryQueries.balances(inventory,warehouse,0,25).content()).anySatisfy(x->{assertThat(x.mappingId()).isEqualTo(enabled.id());assertThat(x.availableQuantity()).isEqualByComparingTo("6");});
  var competing=orders.create(sales,new SalesOrderService.Create(activeCustomer.id(),warehouse,UUID.randomUUID(),List.of(new SalesOrderService.LineInput(product,"KG",new BigDecimal("7"),BigDecimal.ZERO)),"Competing order"));
  assertThatThrownBy(()->orders.submit(sales,competing.id(),competing.version(),"Would oversell")).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM inventory_reservations WHERE sales_order_id=?",Integer.class,b(competing.id()))).isZero();
  assertThatThrownBy(()->orders.dispatch(sales,draft.id(),new SalesOrderService.DispatchCommand(UUID.randomUUID(),List.of(new SalesOrderService.DispatchLineInput(draft.lines().getFirst().id(),BigDecimal.ONE)),"Wrong role"))).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
  orders.decide(admin,draft.id(),submitted.version(),"APPROVED","Independent order approval");orders.clearPayment(sales,draft.id(),"EXT-"+suffix,"Manual external payment verified");
  assertThatThrownBy(()->orders.dispatch(inventory,draft.id(),new SalesOrderService.DispatchCommand(UUID.randomUUID(),List.of(new SalesOrderService.DispatchLineInput(draft.lines().getFirst().id(),new BigDecimal("5"))),"Excess dispatch"))).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sales_dispatches WHERE sales_order_id=?",Integer.class,b(draft.id()))).isZero();
  UUID dispatchKey=UUID.randomUUID();var partial=orders.dispatch(inventory,draft.id(),new SalesOrderService.DispatchCommand(dispatchKey,List.of(new SalesOrderService.DispatchLineInput(draft.lines().getFirst().id(),new BigDecimal("2"))),"Partial dispatch"));
  assertThat(orders.dispatch(inventory,draft.id(),new SalesOrderService.DispatchCommand(dispatchKey,List.of(new SalesOrderService.DispatchLineInput(draft.lines().getFirst().id(),new BigDecimal("2"))),"Partial dispatch")).id()).isEqualTo(partial.id());
  assertThat(jdbc.queryForObject("SELECT sellable_quantity FROM inventory_balances WHERE mapping_id=?",BigDecimal.class,b(enabled.id()))).isEqualByComparingTo("8");
  assertThat(jdbc.queryForObject("SELECT carrying_value FROM inventory_balances WHERE mapping_id=?",BigDecimal.class,b(enabled.id()))).isEqualByComparingTo("80.000000");
  assertThat(inventoryQueries.balances(inventory,warehouse,0,25).content()).anySatisfy(x->{assertThat(x.mappingId()).isEqualTo(enabled.id());assertThat(x.availableQuantity()).isEqualByComparingTo("6");});
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_movements m JOIN inventory_source_documents src ON src.id=m.source_document_id JOIN sales_dispatches d ON d.id=src.document_id WHERE m.movement_type='ISSUE' AND src.document_type='SALES_DISPATCH' AND d.sales_order_id=?",Integer.class,b(draft.id()))).isEqualTo(1);
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE resource_type='SALES_ORDER' AND resource_id=?",Integer.class,b(draft.id()))).isGreaterThanOrEqualTo(5);
  assertThat(orders.get(sales,draft.id()).status()).isEqualTo("PARTIALLY_DISPATCHED");
  orders.cancel(sales,draft.id(),orders.get(sales,draft.id()).version(),"Cancel remainder");
  assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(reserved_quantity-dispatched_quantity-released_quantity),0) FROM inventory_reservations WHERE mapping_id=? AND status='ACTIVE'",BigDecimal.class,b(enabled.id()))).isEqualByComparingTo("0");
  assertThat(jdbc.queryForObject("SELECT status FROM sales_orders WHERE id=?",String.class,b(draft.id()))).isEqualTo("PARTIALLY_CANCELLED");
  assertThat(inventoryQueries.balances(inventory,warehouse,0,25).content()).anySatisfy(x->{assertThat(x.mappingId()).isEqualTo(enabled.id());assertThat(x.availableQuantity()).isEqualByComparingTo("8");});
 }

 private CustomerService.Input input(String name){return new CustomerService.Input(name,"Primary","sales-test@example.test","+911234567890",null,"Immediate","1 Billing Street",null,"Pune","Maharashtra","411001","2 Shipping Street",null,"Pune","Maharashtra","411001");}
 private Jwt principal(String role,UUID warehouse,boolean global){UUID employee=UUID.randomUUID(),session=UUID.randomUUID();String suffix=employee.toString().substring(0,8).toUpperCase();jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,lifecycle_status) VALUES(?,?,?,?,'ACTIVE')",b(employee),"SF-"+suffix,employee+"@sales-test.example","Sales test");
  if(role.equals("SUPER_ADMIN"))jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",b(UUID.randomUUID()),b(employee));else if(warehouse!=null){UUID assignment=UUID.randomUUID();jdbc.update("INSERT INTO employee_warehouse_assignments(id,employee_id,warehouse_id) VALUES(?,?,?)",b(assignment),b(employee),b(warehouse));jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code,warehouse_assignment_id,warehouse_id) VALUES(?,?,?,?,?)",b(UUID.randomUUID()),b(employee),role,b(assignment),b(warehouse));}
  if(global)jdbc.update("INSERT INTO employee_global_grants(id,employee_id,role_code,granted_by) VALUES(?,?,?,?)",b(UUID.randomUUID()),b(employee),role,b(employee));jdbc.update("INSERT INTO authentication_sessions(id,employee_id,authorization_version,absolute_expires_at,last_reauthenticated_at) VALUES(?,?,0,CURRENT_TIMESTAMP(6)+INTERVAL 8 HOUR,CURRENT_TIMESTAMP(6))",b(session),b(employee));return Jwt.withTokenValue("sales-test").header("alg","RS256").subject(employee.toString()).claim("sid",session.toString()).claim("authorization_version",0L).build();}
 private static byte[] b(UUID id){return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();}
}
