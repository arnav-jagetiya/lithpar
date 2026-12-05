package com.stockguard.order.repository;

import com.stockguard.order.domain.OrderStatus;
import com.stockguard.order.dto.OrderResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Spring JDBC data operations for high-concurrency order creation,
 * conflict-aware order number generation, and product snapshot locking.
 */
@Repository
public class JdbcOrderOperations {

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd");
    private final SecureRandom secureRandom = new SecureRandom();
    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public JdbcOrderOperations(ObjectProvider<JdbcTemplate> jdbcTemplateProvider) {
        this.jdbcTemplate = jdbcTemplateProvider != null ? jdbcTemplateProvider.getIfAvailable() : null;
    }

    public JdbcOrderOperations(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public record LockedProductSnapshot(
            UUID id,
            String sku,
            String name,
            String baseUom,
            boolean allowFractional,
            boolean active
    ) {}

    public String getOrganizationDefaultCurrency(UUID organizationId) {
        List<String> rows = jdbcTemplate.query(
                "SELECT default_currency FROM organizations WHERE id = ?",
                (rs, rowNum) -> rs.getString("default_currency"),
                organizationId
        );
        return rows.isEmpty() || rows.get(0) == null || rows.get(0).isBlank() ? "INR" : rows.get(0);
    }

    public boolean existsActiveOrderByExternalReference(UUID organizationId, String externalOrderReference) {
        if (externalOrderReference == null || externalOrderReference.isBlank()) {
            return false;
        }
        Boolean exists = jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM orders WHERE organization_id = ? AND external_order_reference = ? AND status <> 'CANCELLED')",
                Boolean.class,
                organizationId,
                externalOrderReference
        );
        return Boolean.TRUE.equals(exists);
    }

    /**
     * Acquires shared locks (FOR SHARE) on products in strictly canonical ascending ID order.
     */
    public List<LockedProductSnapshot> lockAndGetProductsForSnapshot(UUID organizationId, List<UUID> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<UUID> sorted = new ArrayList<>(new HashSet<>(productIds));
        Collections.sort(sorted);
        String inSql = String.join(",", Collections.nCopies(sorted.size(), "?"));
        String sql = "SELECT id, sku, name, base_uom, allow_fractional, active FROM products WHERE organization_id = ? AND id IN ("
                + inSql + ") ORDER BY id ASC FOR SHARE";

        List<Object> params = new ArrayList<>();
        params.add(organizationId);
        params.addAll(sorted);

        return jdbcTemplate.query(sql, (rs, rowNum) -> new LockedProductSnapshot(
                UUID.fromString(rs.getString("id")),
                rs.getString("sku"),
                rs.getString("name"),
                rs.getString("base_uom"),
                rs.getBoolean("allow_fractional"),
                rs.getBoolean("active")
        ), params.toArray());
    }

    public String generateOrderNumber() {
        byte[] randomBytes = new byte[16];
        secureRandom.nextBytes(randomBytes);
        StringBuilder hex = new StringBuilder(32);
        for (byte b : randomBytes) {
            hex.append(String.format("%02X", b));
        }
        String datePart = LocalDate.now(ZoneOffset.UTC).format(DATE_FORMATTER);
        return "ORD-" + datePart + "-" + hex;
    }

    /**
     * Attempts conflict-aware order insertion using {@code ON CONFLICT DO NOTHING RETURNING id}
     * without aborting the PostgreSQL transaction on either order-number or active-external-reference collisions.
     */
    public Optional<UUID> tryInsertOrder(
            UUID id,
            UUID organizationId,
            String orderNumber,
            String customerReference,
            String externalOrderReference,
            String currency,
            BigDecimal totalAmount,
            UUID actorUserId
    ) {
        String sql = """
                INSERT INTO orders (
                    id, organization_id, order_number, customer_reference, external_order_reference,
                    status, currency, total_amount, actor_user_id, created_at, updated_at
                ) VALUES (
                    ?, ?, ?, ?, ?,
                    'PENDING', ?, ?, ?, NOW(), NOW()
                ) ON CONFLICT DO NOTHING
                RETURNING id;
                """;

        List<UUID> result = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> UUID.fromString(rs.getString("id")),
                id, organizationId, orderNumber, customerReference, externalOrderReference,
                currency, totalAmount, actorUserId
        );

        return result.isEmpty() ? Optional.empty() : Optional.of(result.get(0));
    }

    public void insertOrderItem(
            UUID id,
            UUID organizationId,
            UUID orderId,
            int lineNumber,
            UUID productId,
            String skuSnapshot,
            String nameSnapshot,
            long quantity,
            BigDecimal unitPrice
    ) {
        insertOrderItem(id, organizationId, orderId, lineNumber, productId, skuSnapshot, nameSnapshot, "UNIT", BigDecimal.valueOf(quantity), unitPrice);
    }

    public void insertOrderItem(
            UUID id,
            UUID organizationId,
            UUID orderId,
            int lineNumber,
            UUID productId,
            String skuSnapshot,
            String nameSnapshot,
            String uomSnapshot,
            BigDecimal quantity,
            BigDecimal unitPrice
    ) {
        String sql = """
                INSERT INTO order_items (
                    id, organization_id, order_id, line_number, product_id,
                    sku_snapshot, name_snapshot, uom_snapshot, quantity, unit_price, created_at
                ) VALUES (
                    ?, ?, ?, ?, ?,
                    ?, ?, ?, ?, ?, NOW()
                );
                """;
        jdbcTemplate.update(
                sql,
                id, organizationId, orderId, lineNumber, productId,
                skuSnapshot, nameSnapshot, uomSnapshot, quantity, unitPrice
        );
    }

    public void updateOrderStatus(UUID organizationId, UUID orderId, OrderStatus status) {
        String sql = """
                UPDATE orders
                SET status = ?,
                    updated_at = NOW()
                WHERE organization_id = ? AND id = ?
                """;
        jdbcTemplate.update(sql, status.name(), organizationId, orderId);
    }

    public Optional<OrderResponse> findOrderSummary(UUID organizationId, UUID orderId) {
        String sql = """
                SELECT o.id, o.organization_id, o.order_number, o.customer_reference, o.external_order_reference,
                       o.status, o.currency, o.total_amount, o.created_at, o.updated_at,
                       (SELECT COUNT(*) FROM order_items oi WHERE oi.organization_id = o.organization_id AND oi.order_id = o.id) AS item_count
                FROM orders o
                WHERE o.organization_id = ? AND o.id = ?
                """;
        List<OrderResponse> rows = jdbcTemplate.query(sql, (rs, rowNum) -> {
            Timestamp createdTs = rs.getTimestamp("created_at");
            Timestamp updatedTs = rs.getTimestamp("updated_at");
            return new OrderResponse(
                    rs.getObject("id", UUID.class),
                    rs.getObject("organization_id", UUID.class),
                    rs.getString("order_number"),
                    rs.getString("customer_reference"),
                    rs.getString("external_order_reference"),
                    OrderStatus.valueOf(rs.getString("status")),
                    rs.getString("currency"),
                    rs.getBigDecimal("total_amount"),
                    rs.getInt("item_count"),
                    createdTs != null ? createdTs.toInstant() : Instant.now(),
                    updatedTs != null ? updatedTs.toInstant() : Instant.now()
            );
        }, organizationId, orderId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }
}
