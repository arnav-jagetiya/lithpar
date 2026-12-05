package com.stockguard.organization.dto;

import com.stockguard.organization.domain.Organization;

import java.time.Instant;
import java.util.UUID;

public record OrganizationSettingsResponse(
        UUID id,
        String name,
        String defaultCurrency,
        String timezone,
        Instant updatedAt
) {
    public static OrganizationSettingsResponse fromDomain(Organization organization) {
        return new OrganizationSettingsResponse(
                organization.getId(),
                organization.getName(),
                organization.getDefaultCurrency(),
                organization.getTimezone(),
                organization.getUpdatedAt()
        );
    }
}
