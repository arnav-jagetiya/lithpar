package com.stockguard.inventory.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.stockguard.shared.jackson.QuantityPlainStringSerializer;
import com.stockguard.shared.validation.NumericQuantityValidator;

import java.math.BigDecimal;
import java.util.UUID;

public record ReconciliationDiscrepancy(
        UUID productId,
        UUID warehouseId,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal balanceOnHand,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal ledgerOnHandSum,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal balanceReserved,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal ledgerReservedSum,
        String discrepancyType
) {
    public ReconciliationDiscrepancy {
        balanceOnHand = NumericQuantityValidator.normalize(balanceOnHand);
        ledgerOnHandSum = NumericQuantityValidator.normalize(ledgerOnHandSum);
        balanceReserved = NumericQuantityValidator.normalize(balanceReserved);
        ledgerReservedSum = NumericQuantityValidator.normalize(ledgerReservedSum);
    }

    public ReconciliationDiscrepancy(
            UUID productId,
            UUID warehouseId,
            long balanceOnHand,
            long ledgerOnHandSum,
            long balanceReserved,
            long ledgerReservedSum,
            String discrepancyType
    ) {
        this(
                productId,
                warehouseId,
                BigDecimal.valueOf(balanceOnHand),
                BigDecimal.valueOf(ledgerOnHandSum),
                BigDecimal.valueOf(balanceReserved),
                BigDecimal.valueOf(ledgerReservedSum),
                discrepancyType
        );
    }
}
