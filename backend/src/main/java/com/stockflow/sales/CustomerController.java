package com.stockflow.sales;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
@RequestMapping("/api/customers")
class CustomerController {
 private final CustomerService service; CustomerController(CustomerService service){this.service=service;}
 @PostMapping ResponseEntity<CustomerService.Customer> create(@AuthenticationPrincipal Jwt p,@Valid @RequestBody CustomerRequest r){var c=service.create(p,r.input());return ResponseEntity.created(java.net.URI.create("/api/customers/"+c.id())).body(c);}
 @GetMapping CustomerService.Page search(@AuthenticationPrincipal Jwt p,@RequestParam(required=false)String search,@RequestParam(required=false)String status,@RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="25")int size){return service.search(p,search,status,page,size);}
 @GetMapping("/{id}") CustomerService.Customer get(@AuthenticationPrincipal Jwt p,@PathVariable UUID id){return service.get(p,id);}
 @PutMapping("/{id}") CustomerService.Customer update(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody UpdateRequest r){return service.update(p,id,r.input(),r.expectedVersion());}
 @PostMapping("/{id}/approval-submissions") CustomerService.Customer submit(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody Version r){return service.submit(p,id,r.expectedVersion());}
 @PostMapping("/{id}/approval-decisions") CustomerService.Customer decide(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody Decision r){return service.decide(p,id,r.expectedVersion(),r.outcome(),r.reason());}
 @PostMapping("/{id}/{action}") CustomerService.Customer lifecycle(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@PathVariable String action,@Valid @RequestBody VersionReason r){return service.transition(p,id,r.expectedVersion(),action,r.reason());}
 record CustomerRequest(@NotBlank @Size(max=200)String legalName,String contactName,String email,String phone,String gstin,String paymentTerms,@NotBlank String billingLine1,String billingLine2,@NotBlank String billingCity,@NotBlank String billingState,@NotBlank String billingPostalCode,@NotBlank String shippingLine1,String shippingLine2,@NotBlank String shippingCity,@NotBlank String shippingState,@NotBlank String shippingPostalCode){CustomerService.Input input(){return new CustomerService.Input(legalName,contactName,email,phone,gstin,paymentTerms,billingLine1,billingLine2,billingCity,billingState,billingPostalCode,shippingLine1,shippingLine2,shippingCity,shippingState,shippingPostalCode);}}
 record UpdateRequest(@NotNull Long expectedVersion,@NotBlank @Size(max=200)String legalName,String contactName,String email,String phone,String gstin,String paymentTerms,@NotBlank String billingLine1,String billingLine2,@NotBlank String billingCity,@NotBlank String billingState,@NotBlank String billingPostalCode,@NotBlank String shippingLine1,String shippingLine2,@NotBlank String shippingCity,@NotBlank String shippingState,@NotBlank String shippingPostalCode){CustomerService.Input input(){return new CustomerService.Input(legalName,contactName,email,phone,gstin,paymentTerms,billingLine1,billingLine2,billingCity,billingState,billingPostalCode,shippingLine1,shippingLine2,shippingCity,shippingState,shippingPostalCode);}}
 record Version(@NotNull Long expectedVersion){} record Decision(@NotNull Long expectedVersion,@NotBlank String outcome,@NotBlank String reason){} record VersionReason(@NotNull Long expectedVersion,@NotBlank String reason){}
}
