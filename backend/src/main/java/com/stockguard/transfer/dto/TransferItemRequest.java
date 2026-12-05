package com.stockguard.transfer.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.UUID;

public record TransferItemRequest(
        @NotNull(message = "Product ID is required")
        UUID productId,

        @NotNull(message = "Quantity is required")
        @DecimalMin(value = "0", inclusive = false, message = "Quantity must be strictly positive")
        BigDecimal quantity
) {
    public TransferItemRequest(UUID productId, long quantity) {
        this(productId, BigDecimal.valueOf(quantity));
    }
}
