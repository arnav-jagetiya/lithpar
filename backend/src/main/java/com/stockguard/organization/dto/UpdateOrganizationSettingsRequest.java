package com.stockguard.organization.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record UpdateOrganizationSettingsRequest(
        @NotBlank(message = "defaultCurrency must not be blank")
        @Size(min = 3, max = 3, message = "defaultCurrency must be a 3-letter ISO-4217 currency code")
        String defaultCurrency,

        @NotBlank(message = "timezone must not be blank")
        @Size(max = 64, message = "timezone must not exceed 64 characters")
        String timezone
) {}
