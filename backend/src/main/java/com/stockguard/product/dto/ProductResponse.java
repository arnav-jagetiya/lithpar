package com.stockguard.product.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.stockguard.product.domain.Product;
import com.stockguard.shared.jackson.QuantityPlainStringSerializer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record ProductResponse(
        UUID id,
        UUID organizationId,
        String sku,
        String normalizedSku,
        String name,
        String description,
        String baseUom,
        boolean allowFractional,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal reorderThreshold,
        boolean active,
        boolean hasUsageHistory,
        Instant createdAt,
        Instant updatedAt
) {
    public static ProductResponse fromDomain(Product product) {
        return fromDomain(product, false);
    }

    public static ProductResponse fromDomain(Product product, boolean hasUsageHistory) {
        return new ProductResponse(
                product.getId(),
                product.getOrganizationId(),
                product.getSku(),
                product.getNormalizedSku(),
                product.getName(),
                product.getDescription(),
                product.getBaseUom(),
                product.isAllowFractional(),
                product.getReorderThreshold(),
                product.isActive(),
                hasUsageHistory,
                product.getCreatedAt(),
                product.getUpdatedAt()
        );
    }
}
