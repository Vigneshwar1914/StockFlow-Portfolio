package com.stockflow.warehouse;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/warehouses")
class WarehouseController {
    private final WarehouseService warehouses;
    WarehouseController(WarehouseService warehouses) { this.warehouses=warehouses; }

    @PostMapping
    ResponseEntity<WarehouseService.WarehouseResponse> create(@AuthenticationPrincipal Jwt actor,@Valid @RequestBody MasterRequest input) {
        var created=warehouses.create(actor,input.command());
        return ResponseEntity.created(URI.create("/api/warehouses/"+created.id())).body(created);
    }
    @GetMapping
    WarehouseService.WarehousePage search(@AuthenticationPrincipal Jwt actor,@RequestParam(required=false) String query,
            @RequestParam(required=false) String lifecycleStatus,@RequestParam(required=false) String type,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="25") int size) {
        return warehouses.search(actor,query,lifecycleStatus,type,page,size);
    }
    @GetMapping("/{id}") WarehouseService.WarehouseResponse get(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id) { return warehouses.get(actor,id); }
    @PutMapping("/{id}") WarehouseService.WarehouseResponse update(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody UpdateRequest input) {
        return warehouses.update(actor,id,input.command(),input.expectedVersion(),input.reason(),input.addressChangeType());
    }
    @PostMapping("/{id}/activate") WarehouseService.WarehouseResponse activate(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody VersionRequest input) { return warehouses.activate(actor,id,input.expectedVersion()); }
    @PostMapping("/{id}/suspend") WarehouseService.WarehouseResponse suspend(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody SuspendRequest input) { return warehouses.suspend(actor,id,input.expectedVersion(),input.category(),input.reason()); }
    @PostMapping("/{id}/resume") WarehouseService.WarehouseResponse resume(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody VersionRequest input) { return warehouses.resume(actor,id,input.expectedVersion()); }
    @PutMapping("/{id}/operational-controls") WarehouseService.WarehouseResponse controls(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody ControlsRequest input) { return warehouses.setControls(actor,id,input.command()); }
    @PostMapping("/{id}/begin-closure") WarehouseService.WarehouseResponse beginClosure(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody ReasonVersionRequest input) { return warehouses.beginClosure(actor,id,input.expectedVersion(),input.reason()); }
    @PostMapping("/{id}/cancel-closure") WarehouseService.WarehouseResponse cancelClosure(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody ReasonVersionRequest input) { return warehouses.cancelClosure(actor,id,input.expectedVersion(),input.reason()); }
    @GetMapping("/{id}/closure-eligibility") WarehouseService.ClosureEvaluation closureEligibility(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id) { return warehouses.closureEligibility(actor,id); }
    @PostMapping("/{id}/close") WarehouseService.WarehouseResponse close(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody ReasonVersionRequest input) { return warehouses.close(actor,id,input.expectedVersion(),input.reason()); }
    @PutMapping("/{id}/primary-manager") WarehouseService.WarehouseResponse manager(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody ManagerRequest input) { return warehouses.primaryManager(actor,id,input.employeeId(),input.expectedVersion(),input.reason()); }
    @GetMapping("/{id}/eligibility") WarehouseService.Eligibility eligibility(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@RequestParam String operation) { return warehouses.evaluate(actor,id,operation); }
    @GetMapping("/{id}/history") List<Map<String,Object>> history(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id) { return warehouses.history(actor,id); }

    record MasterRequest(@NotBlank @Size(max=150) String name,@NotBlank String type,@Size(max=1000) String description,
            @Size(max=200) String addressLine1,@Size(max=200) String addressLine2,@Size(max=100) String city,
            @Size(max=100) String state,@Size(max=12) String postalCode,@Size(max=64) String timeZone,
            @Size(max=150) String contactName,@Email @Size(max=254) String contactEmail,@Size(max=32) String contactPhone,
            Object operatingHours) {
        WarehouseService.MasterInput command() { return new WarehouseService.MasterInput(name,type,description,addressLine1,addressLine2,city,state,postalCode,timeZone,contactName,contactEmail,contactPhone,operatingHours); }
    }
    record UpdateRequest(@NotBlank @Size(max=150) String name,@NotBlank String type,@Size(max=1000) String description,
            @Size(max=200) String addressLine1,@Size(max=200) String addressLine2,@Size(max=100) String city,
            @Size(max=100) String state,@Size(max=12) String postalCode,@Size(max=64) String timeZone,
            @Size(max=150) String contactName,@Email @Size(max=254) String contactEmail,@Size(max=32) String contactPhone,
            Object operatingHours,@NotNull @PositiveOrZero Long expectedVersion,@NotBlank @Size(max=1000) String reason,
            String addressChangeType) {
        WarehouseService.MasterInput command() { return new WarehouseService.MasterInput(name,type,description,addressLine1,addressLine2,city,state,postalCode,timeZone,contactName,contactEmail,contactPhone,operatingHours); }
    }
    record VersionRequest(@NotNull @PositiveOrZero Long expectedVersion) { }
    record ReasonVersionRequest(@NotNull @PositiveOrZero Long expectedVersion,@NotBlank @Size(max=1000) String reason) { }
    record SuspendRequest(@NotNull @PositiveOrZero Long expectedVersion,@NotBlank String category,@NotBlank @Size(max=1000) String reason) { }
    record ControlsRequest(boolean allowNewProcurement,boolean allowNewSalesOrders,boolean allowIncomingTransfers,boolean allowOutgoingTransfers,
                           boolean safetyRestriction,@NotNull @PositiveOrZero Long expectedVersion,@NotBlank @Size(max=1000) String reason) {
        WarehouseService.ControlsInput command() { return new WarehouseService.ControlsInput(allowNewProcurement,allowNewSalesOrders,allowIncomingTransfers,allowOutgoingTransfers,safetyRestriction,expectedVersion,reason); }
    }
    record ManagerRequest(UUID employeeId,@NotNull @PositiveOrZero Long expectedVersion,@NotBlank @Size(max=1000) String reason) { }
}
