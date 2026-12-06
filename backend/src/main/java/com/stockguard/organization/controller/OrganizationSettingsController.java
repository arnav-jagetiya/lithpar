package com.stockguard.organization.controller;

import com.stockguard.organization.dto.OrganizationSettingsResponse;
import com.stockguard.organization.dto.UpdateOrganizationSettingsRequest;
import com.stockguard.organization.service.OrganizationSettingsService;
import com.stockguard.security.context.OrganizationContext;
import com.stockguard.security.context.OrganizationContextHolder;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST controller exposing active tenant organization settings ({@code defaultCurrency}, {@code timezone}).
 */
@RestController
@RequestMapping("/api/organizations/current/settings")
@Profile("!test")
@Tag(name = "Organization Settings", description = "Tenant default currency and IANA timezone localization settings")
public class OrganizationSettingsController {

    private final OrganizationSettingsService organizationSettingsService;

    public OrganizationSettingsController(OrganizationSettingsService organizationSettingsService) {
        this.organizationSettingsService = organizationSettingsService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('membership:view')")
    public ResponseEntity<OrganizationSettingsResponse> getCurrentSettings() {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        return ResponseEntity.ok(organizationSettingsService.getSettings(context.organizationId()));
    }

    @PatchMapping
    @PreAuthorize("hasAuthority('membership:manage')")
    public ResponseEntity<OrganizationSettingsResponse> updateCurrentSettings(
            @Valid @RequestBody UpdateOrganizationSettingsRequest request
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        return ResponseEntity.ok(organizationSettingsService.updateSettings(
                context.organizationId(),
                context.userId(),
                request
        ));
    }
}
