package com.stockguard.security.dto;

import com.stockguard.organization.domain.Organization;
import com.stockguard.organization.domain.Role;

import java.util.UUID;

public record OrganizationSummaryDto(
        UUID id,
        String name,
        Role role,
        String defaultCurrency,
        String timezone
) {
    public OrganizationSummaryDto(UUID id, String name, Role role) {
        this(id, name, role, Organization.DEFAULT_CURRENCY, Organization.DEFAULT_TIMEZONE);
    }
}
