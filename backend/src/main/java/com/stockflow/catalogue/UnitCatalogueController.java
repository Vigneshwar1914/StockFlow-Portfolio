package com.stockflow.catalogue;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/units")
class UnitCatalogueController {
    private final UnitCatalogueService units;

    UnitCatalogueController(UnitCatalogueService units) { this.units = units; }

    @GetMapping
    List<UnitCatalogueService.UnitResponse> list(@AuthenticationPrincipal Jwt principal) {
        return units.list(principal);
    }

    @GetMapping("/{code}")
    UnitCatalogueService.UnitResponse get(@AuthenticationPrincipal Jwt principal, @PathVariable String code) {
        return units.get(principal, code);
    }
}
