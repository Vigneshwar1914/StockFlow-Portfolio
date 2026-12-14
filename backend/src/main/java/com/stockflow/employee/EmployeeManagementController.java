package com.stockflow.employee;

import org.springframework.http.ResponseEntity;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

/** Employee administration API; service transactions revalidate the Super Admin principal and target scope. */
@RestController
@RequestMapping("/api/employees")
class EmployeeManagementController {
    private final EmployeeManagementService employees;
    private final EmployeeEmailChangeService emailChanges;
    private final com.stockflow.auth.IpLoginRateLimiter ipLimiter;

    EmployeeManagementController(EmployeeManagementService employees, EmployeeEmailChangeService emailChanges,
                                 com.stockflow.auth.IpLoginRateLimiter ipLimiter) { this.employees = employees; this.emailChanges=emailChanges; this.ipLimiter=ipLimiter; }

    @PostMapping
    ResponseEntity<EmployeeManagementService.EmployeeDetails> create(@AuthenticationPrincipal Jwt actor,
            @Valid @RequestBody EmployeeManagementService.CreateEmployee input) {
        var created = employees.create(actor, input);
        return ResponseEntity.created(URI.create("/api/employees/" + created.id())).body(created);
    }

    @GetMapping
    EmployeeManagementService.EmployeePage list(@AuthenticationPrincipal Jwt actor,
            @RequestParam(required = false) String search, @RequestParam(required = false) EmployeeLifecycleStatus lifecycle,
            @RequestParam(required = false) EmployeeAccessStore.Role role, @RequestParam(required = false) UUID warehouse,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return employees.list(actor, search, lifecycle, role, warehouse, page, size);
    }

    @GetMapping("/{id}")
    EmployeeManagementService.EmployeeDetails details(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id) {
        return employees.details(actor, id);
    }

    @PutMapping("/{id}/profile")
    EmployeeManagementService.EmployeeDetails update(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody EmployeeManagementService.Profile input) {
        return employees.update(actor, id, input);
    }

    @PostMapping("/{id}/email-change-requests")
    ResponseEntity<Void> requestEmailChange(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody EmailChangeRequest input, jakarta.servlet.http.HttpServletRequest request) {
        ipLimiter.checkAndCount(request);
        emailChanges.request(actor,id,input.proposedEmail(),input.currentPassword());
        return ResponseEntity.accepted().cacheControl(org.springframework.http.CacheControl.noStore()).build();
    }

    @PostMapping("/{id}/deactivation")
    ResponseEntity<Void> deactivate(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id) {
        employees.deactivate(actor, id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/reactivation")
    ResponseEntity<Void> reactivate(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id) {
        employees.reactivate(actor, id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/activation-requests")
    ResponseEntity<Void> resendActivation(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id) {
        employees.resendActivation(actor, id);
        return ResponseEntity.accepted().cacheControl(org.springframework.http.CacheControl.noStore()).build();
    }

    @PostMapping("/{id}/session-revocations")
    ResponseEntity<Void> revokeSessions(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id) {
        employees.revokeSessions(actor, id);
        return ResponseEntity.noContent().cacheControl(org.springframework.http.CacheControl.noStore()).build();
    }

    @PutMapping("/{id}/account-lock")
    ResponseEntity<Void> lock(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id, @Valid @RequestBody AccountLock input) {
        if (input.locked() == null) throw new IllegalArgumentException("Locked is required.");
        employees.setLocked(actor, id, input.locked());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/warehouse-assignments")
    ResponseEntity<AssignmentCreated> grantWarehouse(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody WarehouseGrant input) {
        return ResponseEntity.status(201).body(new AssignmentCreated(employees.grantWarehouse(actor, id, input.warehouseId())));
    }

    @PostMapping("/{id}/role-assignments")
    ResponseEntity<AssignmentCreated> grantRole(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id,
            @Valid @RequestBody RoleGrant input) {
        return ResponseEntity.status(201).body(new AssignmentCreated(employees.grantRole(actor, id, input.role(), input.warehouseId())));
    }

    @DeleteMapping("/{id}/warehouse-assignments/{assignment}")
    ResponseEntity<Void> revokeWarehouse(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id, @PathVariable UUID assignment) {
        employees.revokeWarehouse(actor, id, assignment);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}/role-assignments/{assignment}")
    ResponseEntity<Void> revokeRole(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id, @PathVariable UUID assignment) {
        employees.revokeRole(actor, id, assignment);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/assignment-history")
    List<EmployeeAccessStore.Assignment> history(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id) {
        return employees.history(actor, id);
    }

    record AccountLock(@NotNull Boolean locked) { }
    record WarehouseGrant(@NotNull UUID warehouseId) { }
    record RoleGrant(@NotNull EmployeeAccessStore.Role role, UUID warehouseId) { }
    record AssignmentCreated(UUID id) { }
    record EmailChangeRequest(@NotBlank @Email @Size(max=254) @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY) String proposedEmail,
                              @NotNull @Size(max=256) @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY) String currentPassword) {
        @Override public String toString(){ return "EmailChangeRequest[redacted]"; }
    }
}
