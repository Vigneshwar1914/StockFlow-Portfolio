package com.stockflow.employee;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth/email-change")
class EmailChangeVerificationController {
    private final EmployeeEmailChangeService emailChanges;
    private final com.stockflow.auth.IpLoginRateLimiter ipLimiter;
    EmailChangeVerificationController(EmployeeEmailChangeService emailChanges, com.stockflow.auth.IpLoginRateLimiter ipLimiter){this.emailChanges=emailChanges;this.ipLimiter=ipLimiter;}

    @PostMapping
    ResponseEntity<Void> verify(@Valid @RequestBody Verification input, jakarta.servlet.http.HttpServletRequest request){
        ipLimiter.checkAndCount(request);
        emailChanges.verify(input.token());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
    record Verification(@NotBlank @Size(max=128) @JsonProperty(access=JsonProperty.Access.WRITE_ONLY) String token){
        @Override public String toString(){return "Verification[redacted]";}
    }
}
