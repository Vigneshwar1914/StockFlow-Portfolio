package com.stockflow.reporting;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/settings")
class SettingsController {
    private final SettingsService service;
    SettingsController(SettingsService service){this.service=service;}

    @GetMapping("/organization")
    ResponseEntity<SettingsService.OrganizationSettings> organization(@AuthenticationPrincipal Jwt p){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.organization(p));}
    @PutMapping("/organization")
    SettingsService.OrganizationSettings organization(@AuthenticationPrincipal Jwt p,@Valid @RequestBody OrganizationRequest r){return service.updateOrganization(p,new SettingsService.OrganizationSettingsInput(r.organizationName(),r.timeZone(),r.expectedVersion(),r.reason()));}
    @GetMapping("/preferences/me")
    ResponseEntity<SettingsService.ProfilePreferences> preferences(@AuthenticationPrincipal Jwt p){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.preferences(p));}
    @PutMapping("/preferences/me")
    SettingsService.ProfilePreferences preferences(@AuthenticationPrincipal Jwt p,@Valid @RequestBody PreferenceRequest r){return service.updatePreferences(p,new SettingsService.ProfilePreferencesInput(r.colorScheme(),r.localeCode(),r.expectedVersion()));}

    record OrganizationRequest(@NotBlank @Size(max=160) String organizationName,@NotBlank @Size(max=64) String timeZone,@NotNull @PositiveOrZero Long expectedVersion,@Size(max=1000) String reason){}
    record PreferenceRequest(@NotBlank String colorScheme,@NotBlank String localeCode,@NotNull @PositiveOrZero Long expectedVersion){}
}
