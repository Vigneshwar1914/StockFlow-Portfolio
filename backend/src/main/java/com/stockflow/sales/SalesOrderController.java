package com.stockflow.sales;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@RestController @RequestMapping("/api/sales-orders")
class SalesOrderController {
 private final SalesOrderService service;SalesOrderController(SalesOrderService service){this.service=service;}
 @PostMapping ResponseEntity<SalesOrderService.Order> create(@AuthenticationPrincipal Jwt p,@Valid @RequestBody CreateRequest r){var o=service.create(p,r.command());return ResponseEntity.created(java.net.URI.create("/api/sales-orders/"+o.id())).body(o);}
 @GetMapping SalesOrderService.Page list(@AuthenticationPrincipal Jwt p,@RequestParam(required=false)UUID warehouseId,@RequestParam(required=false)String status,@RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="25")int size){return service.list(p,warehouseId,status,page,size);}
 @GetMapping("/customer-options")
 SalesOrderService.CustomerOptionPage customerOptions(@AuthenticationPrincipal Jwt principal,
     @RequestParam(defaultValue="") String search, @RequestParam(defaultValue="0") int page,
     @RequestParam(defaultValue="25") int size) {
     return service.customerOptions(principal,search,page,size);
 }
 @GetMapping("/{id}") SalesOrderService.Order get(@AuthenticationPrincipal Jwt p,@PathVariable UUID id){return service.get(p,id);}
 @PostMapping("/{id}/submissions") SalesOrderService.Order submit(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody VersionReason r){return service.submit(p,id,r.expectedVersion(),r.reason());}
 @PostMapping("/{id}/approval-decisions") SalesOrderService.Order decide(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody Decision r){return service.decide(p,id,r.expectedVersion(),r.outcome(),r.reason());}
 @PostMapping("/{id}/payment-clearances") SalesOrderService.Order clearPayment(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody Payment r){return service.clearPayment(p,id,r.externalReference(),r.reason());}
 @PostMapping("/{id}/cancellations") SalesOrderService.Order cancel(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody VersionReason r){return service.cancel(p,id,r.expectedVersion(),r.reason());}
 @PostMapping("/{id}/dispatches") ResponseEntity<SalesOrderService.Dispatch> dispatch(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody DispatchRequest r){return ResponseEntity.status(201).body(service.dispatch(p,id,r.command()));}
 record CreateRequest(@NotNull UUID customerId,@NotNull UUID warehouseId,@NotNull UUID idempotencyKey,@NotNull @Size(min=1,max=50)List<@Valid LineRequest> lines,@NotBlank @Size(max=1000)String reason){SalesOrderService.Create command(){return new SalesOrderService.Create(customerId,warehouseId,idempotencyKey,lines.stream().map(LineRequest::command).toList(),reason);}}
 record LineRequest(@NotNull UUID productId,String unitCode,@NotNull @Positive BigDecimal quantity,BigDecimal discountPercent){SalesOrderService.LineInput command(){return new SalesOrderService.LineInput(productId,unitCode,quantity,discountPercent);}}
 record VersionReason(@NotNull Long expectedVersion,@NotBlank @Size(max=1000)String reason){}record Decision(@NotNull Long expectedVersion,@NotBlank String outcome,@NotBlank @Size(max=1000)String reason){}record Payment(@NotBlank @Size(max=120)String externalReference,@NotBlank @Size(max=1000)String reason){}
 record DispatchRequest(@NotNull UUID idempotencyKey,@NotNull @Size(min=1,max=50)List<@Valid DispatchLine> lines,@NotBlank @Size(max=1000)String reason){SalesOrderService.DispatchCommand command(){return new SalesOrderService.DispatchCommand(idempotencyKey,lines.stream().map(DispatchLine::command).toList(),reason);}}
 record DispatchLine(@NotNull UUID orderLineId,@NotNull @Positive BigDecimal quantity){SalesOrderService.DispatchLineInput command(){return new SalesOrderService.DispatchLineInput(orderLineId,quantity);}}
}
