package com.stockguard.order.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.UUID;

public record OrderItemRequest(
        @NotNull(message = "Product ID is required")
        UUID productId,

        @NotNull(message = "Quantity is required")
        @DecimalMin(value = "0", inclusive = false, message = "Quantity must be strictly positive")
        BigDecimal quantity,

        @NotNull(message = "Unit price is required")
        BigDecimal unitPrice
) {
    public OrderItemRequest(UUID productId, long quantity, BigDecimal unitPrice) {
        this(productId, BigDecimal.valueOf(quantity), unitPrice);
    }
}
