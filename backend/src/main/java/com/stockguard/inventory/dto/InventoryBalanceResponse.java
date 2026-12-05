package com.stockguard.inventory.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.stockguard.inventory.domain.InventoryBalance;
import com.stockguard.shared.jackson.QuantityPlainStringSerializer;
import com.stockguard.shared.validation.NumericQuantityValidator;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record InventoryBalanceResponse(
        UUID id,
        UUID organizationId,
        UUID productId,
        UUID warehouseId,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal onHand,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal reserved,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal available,
        Instant updatedAt
) {
    public static InventoryBalanceResponse fromDomain(InventoryBalance balance) {
        return new InventoryBalanceResponse(
                balance.getId(),
                balance.getOrganizationId(),
                balance.getProductId(),
                balance.getWarehouseId(),
                NumericQuantityValidator.normalize(balance.getOnHandDecimal()),
                NumericQuantityValidator.normalize(balance.getReservedDecimal()),
                NumericQuantityValidator.normalize(balance.getAvailableDecimal()),
                balance.getUpdatedAt()
        );
    }
}
