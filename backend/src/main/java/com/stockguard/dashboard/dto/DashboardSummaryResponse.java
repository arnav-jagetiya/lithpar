package com.stockguard.dashboard.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.stockguard.shared.jackson.QuantityPlainStringSerializer;
import com.stockguard.shared.validation.NumericQuantityValidator;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record DashboardSummaryResponse(
        UUID organizationId,
        Instant generatedAt,
        CatalogSummary catalog,
        InventorySummary inventory,
        ReservationsSummary reservations,
        OrderPipelineSummary orders,
        IntegritySummary integrity,
        List<RecentMovementDto> recentMovements
) {
    public record CatalogSummary(long activeProductsCount, long activeWarehousesCount) {}

    public record InventorySummary(
            @JsonSerialize(using = QuantityPlainStringSerializer.class)
            BigDecimal totalOnHand,
            @JsonSerialize(using = QuantityPlainStringSerializer.class)
            BigDecimal totalReserved,
            @JsonSerialize(using = QuantityPlainStringSerializer.class)
            BigDecimal totalAvailable,
            long outOfStockActiveProductsCount
    ) {
        public InventorySummary {
            totalOnHand = NumericQuantityValidator.normalize(totalOnHand);
            totalReserved = NumericQuantityValidator.normalize(totalReserved);
            totalAvailable = NumericQuantityValidator.normalize(totalAvailable);
        }
    }

    public record ReservationsSummary(
            long activeReservationsCount,
            @JsonSerialize(using = QuantityPlainStringSerializer.class)
            BigDecimal totalReservedUnits
    ) {
        public ReservationsSummary {
            totalReservedUnits = NumericQuantityValidator.normalize(totalReservedUnits);
        }
    }

    public record OrderPipelineSummary(
            long pendingCount,
            long confirmedCount,
            long fulfilledCount,
            long cancelledCount,
            long expiredCount
    ) {
        public OrderPipelineSummary(long pendingCount, long confirmedCount, long fulfilledCount, long cancelledCount) {
            this(pendingCount, confirmedCount, fulfilledCount, cancelledCount, 0L);
        }
    }

    public record IntegritySummary(long openDiscrepanciesCount) {}

    public record RecentMovementDto(
            UUID transactionId,
            String transactionType,
            String referenceType,
            String referenceId,
            Instant createdAt,
            String createdByName
    ) {}
}
