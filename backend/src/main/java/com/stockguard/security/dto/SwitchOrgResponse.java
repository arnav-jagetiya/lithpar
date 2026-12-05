package com.stockguard.security.dto;

import com.stockguard.organization.domain.Organization;
import com.stockguard.organization.domain.Role;

import java.util.Set;
import java.util.UUID;

public record SwitchOrgResponse(
        UUID organizationId,
        String organizationName,
        Role role,
        String defaultCurrency,
        String timezone,
        Set<String> permissions
) {
    public SwitchOrgResponse(UUID organizationId, String organizationName, Role role, Set<String> permissions) {
        this(organizationId, organizationName, role, Organization.DEFAULT_CURRENCY, Organization.DEFAULT_TIMEZONE, permissions);
    }
}
