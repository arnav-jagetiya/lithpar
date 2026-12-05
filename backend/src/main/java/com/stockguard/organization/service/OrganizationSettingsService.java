package com.stockguard.organization.service;

import com.stockguard.audit.service.AuditLogService;
import com.stockguard.organization.domain.Organization;
import com.stockguard.organization.dto.OrganizationSettingsResponse;
import com.stockguard.organization.dto.UpdateOrganizationSettingsRequest;
import com.stockguard.organization.repository.OrganizationRepository;
import com.stockguard.shared.exception.ResourceNotFoundException;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.UUID;

/**
 * Service managing tenant organization localization settings ({@code defaultCurrency} & {@code timezone}).
 */
@Service
@Profile("!test")
public class OrganizationSettingsService {

    private final OrganizationRepository organizationRepository;
    private final AuditLogService auditLogService;

    public OrganizationSettingsService(
            OrganizationRepository organizationRepository,
            AuditLogService auditLogService
    ) {
        this.organizationRepository = Objects.requireNonNull(organizationRepository, "organizationRepository must not be null");
        this.auditLogService = auditLogService;
    }

    @Transactional(readOnly = true)
    public OrganizationSettingsResponse getSettings(UUID organizationId) {
        Organization organization = organizationRepository.findById(organizationId)
                .orElseThrow(() -> new ResourceNotFoundException("Organization not found: " + organizationId));
        return OrganizationSettingsResponse.fromDomain(organization);
    }

    @Transactional
    public OrganizationSettingsResponse updateSettings(
            UUID organizationId,
            UUID actorUserId,
            UpdateOrganizationSettingsRequest request
    ) {
        Objects.requireNonNull(organizationId, "organizationId must not be null");
        Objects.requireNonNull(actorUserId, "actorUserId must not be null");
        if (request == null) {
            throw new IllegalArgumentException("UpdateOrganizationSettingsRequest must not be null");
        }

        // Validate inputs before taking row lock
        String validatedCurrency = Organization.validateAndNormalizeCurrency(request.defaultCurrency());
        String validatedTimezone = Organization.validateAndNormalizeTimezone(request.timezone());

        organizationRepository.lockOrganization(organizationId)
                .orElseThrow(() -> new ResourceNotFoundException("Organization not found: " + organizationId));

        Organization organization = organizationRepository.findById(organizationId)
                .orElseThrow(() -> new ResourceNotFoundException("Organization not found: " + organizationId));

        String oldCurrency = organization.getDefaultCurrency();
        String oldTimezone = organization.getTimezone();

        organization.updateSettings(validatedCurrency, validatedTimezone);
        Organization saved = organizationRepository.saveAndFlush(organization);

        if (auditLogService != null) {
            auditLogService.logOrganizationSettingsUpdated(
                    organizationId,
                    actorUserId,
                    oldCurrency,
                    oldTimezone,
                    saved.getDefaultCurrency(),
                    saved.getTimezone()
            );
        }

        return OrganizationSettingsResponse.fromDomain(saved);
    }
}
