package com.stockflow.platform.security;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth/csrf")
class CsrfController {
    @GetMapping
    ResponseEntity<CsrfResponse> token(CsrfToken token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("Pragma", "no-cache")
                .body(new CsrfResponse(token.getHeaderName(), token.getToken()));
    }
    record CsrfResponse(String headerName, String token) {
        @Override public String toString() { return "CsrfResponse[headerName=" + headerName + ", token=redacted]"; }
    }
}
