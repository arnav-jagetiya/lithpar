package com.stockguard.product.repository;

import com.stockguard.shared.validation.NumericQuantityValidator;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * JDBC concurrency and cross-table invariant helper for {@code ProductService}.
 */
@Repository
@Profile("!test")
public class JdbcProductOperations {

    public record ProductStockSummary(BigDecimal totalOnHand, BigDecimal totalReserved) {
        public boolean hasActiveOrReservedStock() {
            return totalOnHand.compareTo(BigDecimal.ZERO) > 0
                    || totalReserved.compareTo(BigDecimal.ZERO) > 0;
        }
    }

    private final JdbcTemplate jdbcTemplate;

    public JdbcProductOperations(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Acquires {@code FOR NO KEY UPDATE} on the product row inside the active transaction,
     * serializing updates/deactivations against concurrent inventory and order operations that
     * acquire {@code FOR SHARE} on {@code products}.
     */
    public boolean lockProductForUpdate(UUID organizationId, UUID productId) {
        List<UUID> locked = jdbcTemplate.query(
                "SELECT id FROM products WHERE organization_id = ? AND id = ? FOR NO KEY UPDATE",
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                organizationId,
                productId
        );
        return !locked.isEmpty();
    }

    /**
     * Locks all {@code inventory_balances} rows for the product in canonical warehouse order
     * ({@code FOR SHARE}) and returns summed on-hand and reserved quantities.
     */
    public ProductStockSummary lockAndSummarizeStock(UUID organizationId, UUID productId) {
        return jdbcTemplate.queryForObject("""
                SELECT COALESCE(SUM(on_hand), 0) AS total_on_hand,
                       COALESCE(SUM(reserved), 0) AS total_reserved
                FROM (
                    SELECT on_hand, reserved
                    FROM inventory_balances
                    WHERE organization_id = ? AND product_id = ?
                    ORDER BY warehouse_id ASC
                    FOR SHARE
                ) locked_balances
                """,
                (rs, rowNum) -> new ProductStockSummary(
                        NumericQuantityValidator.normalize(rs.getBigDecimal("total_on_hand")),
                        NumericQuantityValidator.normalize(rs.getBigDecimal("total_reserved"))
                ),
                organizationId,
                productId
        );
    }

    /**
     * Lists distinct {@code PENDING} order IDs referencing this product in deterministic order.
     */
    public List<UUID> findPendingOrderIdsForProduct(UUID organizationId, UUID productId) {
        return jdbcTemplate.query("""
                SELECT o.id
                FROM orders o
                WHERE o.organization_id = ?
                  AND o.status = 'PENDING'
                  AND EXISTS (
                      SELECT 1
                      FROM order_items oi
                      WHERE oi.organization_id = o.organization_id
                        AND oi.order_id = o.id
                        AND oi.product_id = ?
                  )
                ORDER BY o.created_at ASC, o.id ASC
                """,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                organizationId,
                productId
        );
    }

    /**
     * Checks all tables governed by DB trigger {@code trg_prevent_used_product_uom_or_fractional_change}.
     */
    public boolean hasUsageHistory(UUID organizationId, UUID productId) {
        Boolean exists = jdbcTemplate.queryForObject("""
                SELECT (
                    EXISTS (SELECT 1 FROM inventory_ledger_entries WHERE organization_id = ? AND product_id = ? LIMIT 1)
                    OR EXISTS (SELECT 1 FROM order_items WHERE organization_id = ? AND product_id = ? LIMIT 1)
                    OR EXISTS (SELECT 1 FROM inventory_balances WHERE organization_id = ? AND product_id = ? LIMIT 1)
                    OR EXISTS (SELECT 1 FROM transfer_items WHERE organization_id = ? AND product_id = ? LIMIT 1)
                    OR EXISTS (SELECT 1 FROM reservation_allocations WHERE organization_id = ? AND product_id = ? LIMIT 1)
                    OR EXISTS (SELECT 1 FROM reconciliation_discrepancies WHERE organization_id = ? AND product_id = ? LIMIT 1)
                )
                """,
                Boolean.class,
                organizationId, productId,
                organizationId, productId,
                organizationId, productId,
                organizationId, productId,
                organizationId, productId,
                organizationId, productId
        );
        return Boolean.TRUE.equals(exists);
    }
}
