package com.stockguard.transfer.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.stockguard.shared.jackson.QuantityPlainStringSerializer;
import com.stockguard.shared.validation.NumericQuantityValidator;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TransferItemResponse(
        UUID id,
        UUID productId,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal quantity,
        Instant createdAt
) {
    public TransferItemResponse {
        quantity = NumericQuantityValidator.normalize(quantity);
    }

    public TransferItemResponse(UUID id, UUID productId, long quantity, Instant createdAt) {
        this(id, productId, BigDecimal.valueOf(quantity), createdAt);
    }
}
