package com.stockguard.reservation.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.stockguard.reservation.domain.ReservationAllocation;
import com.stockguard.shared.jackson.QuantityPlainStringSerializer;
import com.stockguard.shared.validation.NumericQuantityValidator;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record ReservationAllocationResponse(
        UUID id,
        UUID orderItemId,
        UUID productId,
        UUID warehouseId,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal quantity,
        Instant createdAt
) {
    public ReservationAllocationResponse {
        quantity = NumericQuantityValidator.normalize(quantity);
    }

    public static ReservationAllocationResponse fromDomain(ReservationAllocation allocation) {
        return new ReservationAllocationResponse(
                allocation.getId(),
                allocation.getOrderItemId(),
                allocation.getProductId(),
                allocation.getWarehouseId(),
                allocation.getQuantityDecimal(),
                allocation.getCreatedAt()
        );
    }
}
