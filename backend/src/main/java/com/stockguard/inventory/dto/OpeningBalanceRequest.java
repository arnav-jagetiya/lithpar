package com.stockguard.inventory.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.UUID;

public record OpeningBalanceRequest(
        @NotNull(message = "productId must not be null")
        UUID productId,

        @NotNull(message = "warehouseId must not be null")
        UUID warehouseId,

        @NotNull(message = "quantity must not be null")
        @DecimalMin(value = "0", inclusive = false, message = "quantity must be greater than zero")
        BigDecimal quantity,

        String notes
) {
    public OpeningBalanceRequest(UUID productId, UUID warehouseId, long quantity, String notes) {
        this(productId, warehouseId, BigDecimal.valueOf(quantity), notes);
    }
}
