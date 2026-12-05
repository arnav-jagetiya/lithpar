package com.stockguard.inventory.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.stockguard.inventory.domain.DiscrepancyStatus;
import com.stockguard.inventory.domain.DiscrepancyType;
import com.stockguard.inventory.domain.ResolutionSource;
import com.stockguard.shared.jackson.QuantityPlainStringSerializer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record DiscrepancyResponse(
        UUID id,
        UUID organizationId,
        UUID productId,
        UUID warehouseId,
        DiscrepancyType discrepancyType,
        DiscrepancyStatus status,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal observedBalanceOnHand,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal observedLedgerOnHand,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal observedBalanceReserved,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal observedLedgerReserved,
        int consecutiveDetectionCount,
        Instant firstDetectedAt,
        Instant lastDetectedAt,
        Instant lastVerifiedAt,
        UUID assignedToUserId,
        Boolean assignedToUserActive,
        String investigationNotes,
        ResolutionSource resolutionSource,
        String resolutionReason,
        Instant resolvedAt,
        UUID resolvedByUserId,
        int version
) {}
