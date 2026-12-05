package com.stockguard.dashboard.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.stockguard.shared.jackson.QuantityPlainStringSerializer;
import com.stockguard.shared.validation.NumericQuantityValidator;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record WarehouseDashboardResponse(
        UUID organizationId,
        UUID warehouseId,
        String warehouseCode,
        String warehouseName,
        boolean active,
        Instant generatedAt,
        WarehouseInventorySummary inventory,
        WarehouseReservationsSummary reservations,
        DashboardSummaryResponse.IntegritySummary integrity,
        List<DashboardSummaryResponse.RecentMovementDto> recentMovements
) {
    public record WarehouseInventorySummary(
            @JsonSerialize(using = QuantityPlainStringSerializer.class)
            BigDecimal totalOnHand,
            @JsonSerialize(using = QuantityPlainStringSerializer.class)
            BigDecimal totalReserved,
            @JsonSerialize(using = QuantityPlainStringSerializer.class)
            BigDecimal totalAvailable,
            long outOfStockProductsCount
    ) {
        public WarehouseInventorySummary {
            totalOnHand = NumericQuantityValidator.normalize(totalOnHand);
            totalReserved = NumericQuantityValidator.normalize(totalReserved);
            totalAvailable = NumericQuantityValidator.normalize(totalAvailable);
        }
    }

    public record WarehouseReservationsSummary(
            long activeAllocationsCount,
            @JsonSerialize(using = QuantityPlainStringSerializer.class)
            BigDecimal totalAllocatedUnits
    ) {
        public WarehouseReservationsSummary {
            totalAllocatedUnits = NumericQuantityValidator.normalize(totalAllocatedUnits);
        }
    }
}
