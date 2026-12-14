package com.stockflow.employee;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/employees/{employeeId}/global-grants")
class GlobalGrantController {
    private final GlobalGrantService grants;
    GlobalGrantController(GlobalGrantService grants) { this.grants=grants; }

    @PostMapping
    ResponseEntity<GrantCreated> grant(@AuthenticationPrincipal Jwt principal, @PathVariable UUID employeeId,
                                       @Valid @RequestBody GrantRequest request) {
        return ResponseEntity.status(201).body(new GrantCreated(grants.grant(principal,employeeId,request.role(),request.reason())));
    }

    @DeleteMapping("/{grantId}")
    ResponseEntity<Void> revoke(@AuthenticationPrincipal Jwt principal, @PathVariable UUID employeeId,
                                @PathVariable UUID grantId, @Valid @RequestBody ReasonRequest request) {
        grants.revoke(principal,employeeId,grantId,request.reason());
        return ResponseEntity.noContent().build();
    }

    @GetMapping
    List<EmployeeAccessStore.GlobalGrant> history(@AuthenticationPrincipal Jwt principal,@PathVariable UUID employeeId) {
        return grants.history(principal,employeeId);
    }

    record GrantRequest(@NotNull EmployeeAccessStore.Role role,@NotBlank @Size(max=1000) String reason) { }
    record ReasonRequest(@NotBlank @Size(max=1000) String reason) { }
    record GrantCreated(UUID id) { }
}
