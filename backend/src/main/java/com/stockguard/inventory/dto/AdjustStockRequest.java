package com.stockguard.inventory.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.UUID;

public record AdjustStockRequest(
        @NotNull(message = "productId must not be null")
        UUID productId,

        @NotNull(message = "warehouseId must not be null")
        UUID warehouseId,

        @NotNull(message = "delta must not be null")
        BigDecimal delta,

        @NotBlank(message = "Adjustment reason is mandatory")
        @Size(max = 1000, message = "Reason must not exceed 1000 characters")
        String reason,

        UUID referenceId
) {
    public AdjustStockRequest(UUID productId, UUID warehouseId, long delta, String reason, UUID referenceId) {
        this(productId, warehouseId, BigDecimal.valueOf(delta), reason, referenceId);
    }

    @Schema(hidden = true)
    @AssertTrue(message = "Adjustment delta must not be zero")
    public boolean isNonZeroDelta() {
        return delta != null && delta.compareTo(BigDecimal.ZERO) != 0;
    }
}
