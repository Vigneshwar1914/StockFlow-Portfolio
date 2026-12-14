package com.stockflow.supplier;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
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

import java.math.BigDecimal;
import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/suppliers")
class SupplierCatalogueController {
    private final SupplierCatalogueService suppliers;
    SupplierCatalogueController(SupplierCatalogueService suppliers) { this.suppliers=suppliers; }

    @PostMapping
    ResponseEntity<SupplierCatalogueService.SupplierResponse> create(@AuthenticationPrincipal Jwt principal,@Valid @RequestBody SupplierDraft request) {
        var created=suppliers.create(principal,request.command());
        return ResponseEntity.created(URI.create("/api/suppliers/"+created.id())).body(created);
    }
    @GetMapping
    SupplierCatalogueService.SupplierPage search(@AuthenticationPrincipal Jwt principal,@RequestParam(required=false) String search,
            @RequestParam(required=false) String lifecycleStatus,@RequestParam(required=false) String gstin,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="25") int size) {
        return suppliers.search(principal,search,lifecycleStatus,gstin,page,size);
    }
    @GetMapping("/{id}") SupplierCatalogueService.SupplierResponse get(@AuthenticationPrincipal Jwt p,@PathVariable UUID id) { return suppliers.get(p,id); }
    @PutMapping("/{id}") SupplierCatalogueService.SupplierResponse update(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody SupplierUpdate request) {
        return suppliers.update(p,id,request.command(),request.expectedVersion());
    }
    @PostMapping("/{id}/contacts") ResponseEntity<UUID> contact(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody ContactRequest request) {
        return ResponseEntity.status(201).body(suppliers.addContact(p,id,request.command()));
    }
    @PutMapping("/{id}/contacts/{contactId}") ResponseEntity<UUID> replaceContact(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@PathVariable UUID contactId,@Valid @RequestBody ContactRequest request) {
        return ResponseEntity.ok(suppliers.replaceContact(p,id,contactId,request.command()));
    }
    @PostMapping("/{id}/contacts/{contactId}/deactivations") ResponseEntity<Void> deactivateContact(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@PathVariable UUID contactId,@Valid @RequestBody ReasonRequest request) {
        suppliers.deactivateContact(p,id,contactId,request.reason());return ResponseEntity.noContent().build();
    }
    @PostMapping("/{id}/addresses") ResponseEntity<UUID> address(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody AddressRequest request) {
        return ResponseEntity.status(201).body(suppliers.addAddress(p,id,request.command()));
    }
    @PutMapping("/{id}/addresses/{addressId}") ResponseEntity<UUID> replaceAddress(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@PathVariable UUID addressId,@Valid @RequestBody AddressRequest request) {
        return ResponseEntity.ok(suppliers.replaceAddress(p,id,addressId,request.command()));
    }
    @PostMapping("/{id}/addresses/{addressId}/deactivations") ResponseEntity<Void> deactivateAddress(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@PathVariable UUID addressId,@Valid @RequestBody ReasonRequest request) {
        suppliers.deactivateAddress(p,id,addressId,request.reason());return ResponseEntity.noContent().build();
    }
    @PostMapping("/{id}/approval-submissions") SupplierCatalogueService.SupplierResponse submit(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody VersionRequest r) { return suppliers.submit(p,id,r.expectedVersion()); }
    @PostMapping("/{id}/approval-decisions") SupplierCatalogueService.SupplierResponse decide(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody DecisionRequest r) { return suppliers.decide(p,id,r.submittedVersion(),r.decision(),r.reason()); }
    @PostMapping("/{id}/approval-withdrawals") SupplierCatalogueService.SupplierResponse withdraw(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody ReasonedVersionRequest r) { return suppliers.withdraw(p,id,r.expectedVersion(),r.reason()); }
    @PostMapping("/{id}/suspensions") SupplierCatalogueService.SupplierResponse suspend(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody ReasonedVersionRequest r) { return suppliers.transition(p,id,r.expectedVersion(),"suspend",r.reason()); }
    @PostMapping("/{id}/reinstatements") SupplierCatalogueService.SupplierResponse reinstate(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody ReasonedVersionRequest r) { return suppliers.transition(p,id,r.expectedVersion(),"reinstate",r.reason()); }
    @PostMapping("/{id}/archivals") SupplierCatalogueService.SupplierResponse archive(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody ReasonedVersionRequest r) { return suppliers.transition(p,id,r.expectedVersion(),"archive",r.reason()); }
    @PostMapping("/{id}/restorations") SupplierCatalogueService.SupplierResponse restore(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody ReasonedVersionRequest r) { return suppliers.transition(p,id,r.expectedVersion(),"restore",r.reason()); }
    @PostMapping("/{id}/amendments") ResponseEntity<UUID> amendment(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@Valid @RequestBody AmendmentRequest r) {
        SupplierCatalogueService.AddressInput registered=r.registeredAddress()==null?null:new SupplierCatalogueService.AddressInput("REGISTERED",r.registeredAddress().line1(),r.registeredAddress().line2(),r.registeredAddress().city(),r.registeredAddress().state(),r.registeredAddress().postalCode(),true);
        return ResponseEntity.status(201).body(suppliers.submitAmendment(p,id,r.expectedVersion(),new SupplierCatalogueService.AmendmentInput(r.legalName(),r.gstRegistrationStatus(),r.gstin(),registered,r.reason())));
    }
    @PostMapping("/{id}/amendments/{amendmentId}/decisions") SupplierCatalogueService.SupplierResponse decideAmendment(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@PathVariable UUID amendmentId,@Valid @RequestBody DecisionOnlyRequest r) {
        return suppliers.decideAmendment(p,id,amendmentId,r.decision(),r.reason());
    }
    @PostMapping("/{id}/amendments/{amendmentId}/withdrawals") ResponseEntity<Void> withdrawAmendment(@AuthenticationPrincipal Jwt p,@PathVariable UUID id,@PathVariable UUID amendmentId,@Valid @RequestBody ReasonRequest r) {
        suppliers.withdrawAmendment(p,id,amendmentId,r.reason()); return ResponseEntity.noContent().build();
    }
    @GetMapping("/{id}/approval-history") java.util.List<SupplierCatalogueService.ApprovalHistory> approvalHistory(@AuthenticationPrincipal Jwt p,@PathVariable UUID id) { return suppliers.approvalHistory(p,id); }
    @GetMapping("/{id}/amendments") java.util.List<SupplierCatalogueService.AmendmentHistory> amendmentHistory(@AuthenticationPrincipal Jwt p,@PathVariable UUID id) { return suppliers.amendmentHistory(p,id); }

    record SupplierDraft(@Size(max=200) String legalName,@Size(max=200) String tradingName,String supplierType,String gstRegistrationStatus,
        @Size(max=15) String gstin,@Size(max=2000) String description,String paymentTermType,Integer creditDays,
        @PositiveOrZero Integer leadTimeDays,BigDecimal minimumOrderValue,@Size(max=2000) String internalNotes) {
        SupplierCatalogueService.SupplierInput command() { return new SupplierCatalogueService.SupplierInput(legalName,tradingName,supplierType,gstRegistrationStatus,gstin,description,paymentTermType,creditDays,leadTimeDays,minimumOrderValue,internalNotes); }
    }
    record SupplierUpdate(@Size(max=200) String legalName,@Size(max=200) String tradingName,String supplierType,String gstRegistrationStatus,
        @Size(max=15) String gstin,@Size(max=2000) String description,String paymentTermType,Integer creditDays,
        @PositiveOrZero Integer leadTimeDays,BigDecimal minimumOrderValue,@Size(max=2000) String internalNotes,@NotNull Long expectedVersion) {
        SupplierCatalogueService.SupplierInput command() { return new SupplierCatalogueService.SupplierInput(legalName,tradingName,supplierType,gstRegistrationStatus,gstin,description,paymentTermType,creditDays,leadTimeDays,minimumOrderValue,internalNotes); }
    }
    record ContactRequest(@NotBlank @Size(max=200) String name,@Size(max=120) String designation,String email,String phone,Boolean primary) { SupplierCatalogueService.ContactInput command(){return new SupplierCatalogueService.ContactInput(name,designation,email,phone,primary);} }
    record AddressRequest(@NotBlank String type,@NotBlank @Size(max=200) String line1,@Size(max=200) String line2,@NotBlank @Size(max=120) String city,@NotBlank @Size(max=120) String state,@NotBlank @Size(max=16) String postalCode,Boolean defaultAddress) { SupplierCatalogueService.AddressInput command(){return new SupplierCatalogueService.AddressInput(type,line1,line2,city,state,postalCode,defaultAddress);} }
    record VersionRequest(@NotNull Long expectedVersion) { }
    record ReasonedVersionRequest(@NotNull Long expectedVersion,@NotBlank @Size(max=2000) String reason) { }
    record DecisionRequest(@NotNull Long submittedVersion,@NotBlank String decision,@NotBlank @Size(max=2000) String reason) { }
    record DecisionOnlyRequest(@NotBlank String decision,@NotBlank @Size(max=2000) String reason) { }
    record ReasonRequest(@NotBlank @Size(max=2000) String reason) { }
    record AmendmentRequest(@NotNull Long expectedVersion,@Size(max=200) String legalName,String gstRegistrationStatus,@Size(max=15) String gstin,
                            RegisteredAddressRequest registeredAddress,@NotBlank @Size(max=2000) String reason) { }
    record RegisteredAddressRequest(@NotBlank @Size(max=200) String line1,@Size(max=200) String line2,@NotBlank @Size(max=120) String city,
                                    @NotBlank @Size(max=120) String state,@NotBlank @Size(max=16) String postalCode) { }
}
