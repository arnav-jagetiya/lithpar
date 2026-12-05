package com.stockguard.security.dto;

import com.stockguard.organization.domain.Organization;
import com.stockguard.organization.domain.Role;

import java.util.UUID;

public record OrganizationMembershipSummaryDto(
        UUID organizationId,
        String organizationName,
        Role role,
        String defaultCurrency,
        String timezone
) {
    public OrganizationMembershipSummaryDto(UUID organizationId, String organizationName, Role role) {
        this(organizationId, organizationName, role, Organization.DEFAULT_CURRENCY, Organization.DEFAULT_TIMEZONE);
    }
}
