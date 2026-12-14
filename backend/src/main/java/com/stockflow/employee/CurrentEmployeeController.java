package com.stockflow.employee;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/employees/me")
@ConditionalOnProperty(prefix = "stockflow.auth.jwt", name = "enabled", havingValue = "true")
class CurrentEmployeeController {
    private final CurrentEmployeeService employees;
    CurrentEmployeeController(CurrentEmployeeService employees) { this.employees = employees; }

    @GetMapping
    ResponseEntity<CurrentEmployeeService.CurrentEmployee> current(@AuthenticationPrincipal Jwt principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(employees.current(principal));
    }
}
