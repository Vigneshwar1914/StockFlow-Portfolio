package com.stockflow.catalogue;

import com.stockflow.employee.AuthorizationService;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
@Transactional(readOnly = true)
public class UnitCatalogueService {
    private final UnitOfMeasureRepository units;
    private final AuthorizationService authorization;

    UnitCatalogueService(UnitOfMeasureRepository units, AuthorizationService authorization) {
        this.units = units;
        this.authorization = authorization;
    }

    public List<UnitResponse> list(Jwt principal) {
        authorization.requireActiveEmployee(principal);
        return units.findAllByOrderByCodeAsc().stream().map(UnitResponse::from).toList();
    }

    public UnitResponse get(Jwt principal, String code) {
        authorization.requireActiveEmployee(principal);
        if (code == null || !code.matches("[A-Za-z]{1,3}")) throw notFound();
        return units.findByCode(code.toUpperCase(java.util.Locale.ROOT)).map(UnitResponse::from).orElseThrow(UnitCatalogueService::notFound);
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Unit of measure was not found.");
    }

    public record UnitResponse(String code, String displayName, QuantityClassification classification,
                               int maximumFractionalDigits) {
        static UnitResponse from(UnitOfMeasure unit) {
            return new UnitResponse(unit.code(), unit.displayName(), unit.classification(),
                    unit.classification() == QuantityClassification.WHOLE ? 0 : 3);
        }
    }
}
