package com.stockguard.warehouse.repository;

import com.stockguard.shared.validation.NumericQuantityValidator;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * JDBC concurrency and stock-check helper for {@code WarehouseService}.
 */
@Repository
@Profile("!test")
public class JdbcWarehouseOperations {

    public record WarehouseStockSummary(int affectedSkuCount, BigDecimal totalOnHand, BigDecimal totalReserved) {
        public boolean hasActiveOrReservedStock() {
            return totalOnHand.compareTo(BigDecimal.ZERO) > 0
                    || totalReserved.compareTo(BigDecimal.ZERO) > 0;
        }
    }

    private final JdbcTemplate jdbcTemplate;

    public JdbcWarehouseOperations(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Acquires {@code FOR NO KEY UPDATE} on the warehouse row inside the active transaction,
     * serializing updates/deactivations against concurrent inventory and transfer operations that
     * acquire {@code FOR SHARE} on {@code warehouses}.
     */
    public boolean lockWarehouseForUpdate(UUID organizationId, UUID warehouseId) {
        List<UUID> locked = jdbcTemplate.query(
                "SELECT id FROM warehouses WHERE organization_id = ? AND id = ? FOR NO KEY UPDATE",
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                organizationId,
                warehouseId
        );
        return !locked.isEmpty();
    }

    /**
     * Locks all {@code inventory_balances} rows for the warehouse in canonical product order
     * ({@code FOR SHARE}) and summarizes active or reserved stock blocking deactivation.
     */
    public WarehouseStockSummary lockAndSummarizeStock(UUID organizationId, UUID warehouseId) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FILTER (WHERE on_hand > 0 OR reserved > 0) AS affected_sku_count,
                       COALESCE(SUM(on_hand), 0) AS total_on_hand,
                       COALESCE(SUM(reserved), 0) AS total_reserved
                FROM (
                    SELECT on_hand, reserved
                    FROM inventory_balances
                    WHERE organization_id = ? AND warehouse_id = ?
                    ORDER BY product_id ASC
                    FOR SHARE
                ) locked_balances
                """,
                (rs, rowNum) -> new WarehouseStockSummary(
                        rs.getInt("affected_sku_count"),
                        NumericQuantityValidator.normalize(rs.getBigDecimal("total_on_hand")),
                        NumericQuantityValidator.normalize(rs.getBigDecimal("total_reserved"))
                ),
                organizationId,
                warehouseId
        );
    }
}
