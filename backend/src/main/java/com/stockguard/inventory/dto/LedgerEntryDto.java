package com.stockguard.inventory.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.stockguard.shared.jackson.QuantityPlainStringSerializer;
import com.stockguard.shared.validation.NumericQuantityValidator;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record LedgerEntryDto(
        UUID id,
        int entryNumber,
        UUID productId,
        UUID warehouseId,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal onHandDelta,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal reservedDelta,
        Instant createdAt
) {
    public LedgerEntryDto {
        onHandDelta = NumericQuantityValidator.normalize(onHandDelta);
        reservedDelta = NumericQuantityValidator.normalize(reservedDelta);
    }

    public LedgerEntryDto(
            UUID id,
            int entryNumber,
            UUID productId,
            UUID warehouseId,
            long onHandDelta,
            long reservedDelta,
            Instant createdAt
    ) {
        this(id, entryNumber, productId, warehouseId,
                BigDecimal.valueOf(onHandDelta), BigDecimal.valueOf(reservedDelta), createdAt);
    }
}
