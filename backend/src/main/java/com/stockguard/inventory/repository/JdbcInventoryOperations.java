package com.stockguard.inventory.repository;

import com.stockguard.inventory.domain.InventoryBalance;
import com.stockguard.inventory.dto.*;
import com.stockguard.shared.validation.NumericQuantityValidator;
import com.stockguard.transfer.dto.TransferItemResponse;
import com.stockguard.transfer.dto.TransferResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * Spring JDBC repository implementing explicit row-level locking, atomic balance mutations,
 * append-only ledger insertions, and mathematical reconciliation per ADR-003, ADR-004, and ADR-008.
 */
@Repository
@Profile("!test")
public class JdbcInventoryOperations {

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public JdbcInventoryOperations(ObjectProvider<JdbcTemplate> jdbcTemplateProvider) {
        this.jdbcTemplate = jdbcTemplateProvider != null ? jdbcTemplateProvider.getIfAvailable() : null;
    }

    public JdbcInventoryOperations(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public record ProductWarehouseKey(UUID productId, UUID warehouseId) implements Comparable<ProductWarehouseKey> {
        @Override
        public int compareTo(ProductWarehouseKey other) {
            int prodCmp = this.productId.compareTo(other.productId);
            if (prodCmp != 0) {
                return prodCmp;
            }
            return this.warehouseId.compareTo(other.warehouseId);
        }
    }

    /**
     * Idempotently ensures that an inventory_balances row exists for the given product and warehouse.
     * Uses ON CONFLICT DO NOTHING to eliminate insertion race conditions.
     */
    public void ensureBalanceRowExists(UUID organizationId, UUID productId, UUID warehouseId) {
        String sql = """
                INSERT INTO inventory_balances (
                    id, organization_id, product_id, warehouse_id, on_hand, reserved, updated_at
                ) VALUES (
                    gen_random_uuid(), ?, ?, ?, 0, 0, NOW()
                ) ON CONFLICT (organization_id, product_id, warehouse_id) DO NOTHING;
                """;
        jdbcTemplate.update(sql, organizationId, productId, warehouseId);
    }

    /**
     * Acquires an explicit pessimistic row-level lock (FOR UPDATE) on the balance row.
     * Ensures the row exists prior to acquiring the lock.
     */
    public InventoryBalance lockAndGetBalance(UUID organizationId, UUID productId, UUID warehouseId) {
        ensureBalanceRowExists(organizationId, productId, warehouseId);

        String sql = """
                SELECT id, organization_id, product_id, warehouse_id, on_hand, reserved, updated_at
                FROM inventory_balances
                WHERE organization_id = ? AND product_id = ? AND warehouse_id = ?
                FOR UPDATE;
                """;

        return jdbcTemplate.queryForObject(sql, new InventoryBalanceRowMapper(), organizationId, productId, warehouseId);
    }

    /**
     * Acquires {@code FOR UPDATE} on an existing balance row without creating a placeholder row if absent.
     */
    public Optional<InventoryBalance> findAndLockBalanceOptional(UUID organizationId, UUID productId, UUID warehouseId) {
        String sql = """
                SELECT id, organization_id, product_id, warehouse_id, on_hand, reserved, updated_at
                FROM inventory_balances
                WHERE organization_id = ? AND product_id = ? AND warehouse_id = ?
                FOR UPDATE;
                """;

        List<InventoryBalance> rows = jdbcTemplate.query(
                sql, new InventoryBalanceRowMapper(), organizationId, productId, warehouseId
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /**
     * Locks multiple balance rows in strictly canonical order: product_id ASC, warehouse_id ASC per ADR-003.
     * Canonical locking establishes deterministic acquisition order for the specified warehouse, product and
     * inventory-balance rows. It substantially reduces deadlock risk within those lock domains, but does not
     * guarantee system-wide deadlock freedom. Eligible transient database failures are handled through
     * fresh-transaction retries.
     */
    public List<InventoryBalance> lockAndGetBalances(UUID organizationId, List<ProductWarehouseKey> keys) {
        if (keys == null || keys.isEmpty()) {
            return Collections.emptyList();
        }

        // 1. Sort keys strictly in canonical order: product_id ASC, warehouse_id ASC
        List<ProductWarehouseKey> sortedKeys = new ArrayList<>(keys);
        Collections.sort(sortedKeys);

        // 2. Ensure each row exists, then lock sequentially in canonical order
        List<InventoryBalance> locked = new ArrayList<>(sortedKeys.size());
        for (ProductWarehouseKey key : sortedKeys) {
            locked.add(lockAndGetBalance(organizationId, key.productId(), key.warehouseId()));
        }
        return locked;
    }

    /**
     * Updates an existing locked balance row with signed deltas.
     */
    public void updateBalance(UUID balanceId, UUID organizationId, long onHandDelta, long reservedDelta) {
        updateBalance(balanceId, organizationId, BigDecimal.valueOf(onHandDelta), BigDecimal.valueOf(reservedDelta));
    }

    /**
     * Updates an existing locked balance row with signed fixed-scale decimal deltas.
     */
    public void updateBalance(UUID balanceId, UUID organizationId, BigDecimal onHandDelta, BigDecimal reservedDelta) {
        String sql = """
                UPDATE inventory_balances
                SET on_hand = on_hand + ?,
                    reserved = reserved + ?,
                    updated_at = NOW()
                WHERE id = ? AND organization_id = ?;
                """;
        jdbcTemplate.update(sql, onHandDelta, reservedDelta, balanceId, organizationId);
    }

    /**
     * Checks whether an OPENING_BALANCE transaction has ever been recorded historically
     * for the given product and warehouse in this organization.
     */
    public boolean hasOpeningBalanceBeenRecorded(UUID organizationId, UUID productId, UUID warehouseId) {
        String sql = """
                SELECT EXISTS (
                    SELECT 1
                    FROM inventory_transactions t
                    JOIN inventory_ledger_entries l
                      ON t.organization_id = l.organization_id
                     AND t.id = l.transaction_id
                    WHERE t.organization_id = ?
                      AND t.transaction_type = 'OPENING_BALANCE'
                      AND l.product_id = ?
                      AND l.warehouse_id = ?
                );
                """;
        Boolean exists = jdbcTemplate.queryForObject(sql, Boolean.class, organizationId, productId, warehouseId);
        return Boolean.TRUE.equals(exists);
    }

    /**
     * Inserts an inventory transaction header row.
     */
    public void insertTransaction(
            UUID transactionId,
            UUID organizationId,
            String transactionType,
            String referenceType,
            UUID referenceId,
            String notes,
            UUID actorUserId
    ) {
        String sql = """
                INSERT INTO inventory_transactions (
                    id, organization_id, transaction_type, reference_type, reference_id, notes, actor_user_id, created_at
                ) VALUES (
                    ?, ?, ?, ?, ?, ?, ?, NOW()
                );
                """;
        jdbcTemplate.update(sql, transactionId, organizationId, transactionType, referenceType, referenceId, notes, actorUserId);
    }

    /**
     * Inserts an append-only ledger entry row.
     */
    public void insertLedgerEntry(
            UUID entryId,
            UUID organizationId,
            UUID transactionId,
            int entryNumber,
            UUID productId,
            UUID warehouseId,
            long onHandDelta,
            long reservedDelta
    ) {
        insertLedgerEntry(
                entryId, organizationId, transactionId, entryNumber, productId, warehouseId,
                BigDecimal.valueOf(onHandDelta), BigDecimal.valueOf(reservedDelta)
        );
    }

    /**
     * Inserts an append-only ledger entry row with fixed-scale decimal deltas.
     */
    public void insertLedgerEntry(
            UUID entryId,
            UUID organizationId,
            UUID transactionId,
            int entryNumber,
            UUID productId,
            UUID warehouseId,
            BigDecimal onHandDelta,
            BigDecimal reservedDelta
    ) {
        String sql = """
                INSERT INTO inventory_ledger_entries (
                    id, organization_id, transaction_id, entry_number, product_id, warehouse_id,
                    on_hand_delta, reserved_delta, transfer_item_id, transfer_direction, created_at
                ) VALUES (
                    ?, ?, ?, ?, ?, ?,
                    ?, ?, NULL, NULL, NOW()
                );
                """;
        jdbcTemplate.update(sql, entryId, organizationId, transactionId, entryNumber, productId, warehouseId, onHandDelta, reservedDelta);
    }

    /**
     * Retrieves an inventory transaction with all its ledger entries.
     */
    public Optional<InventoryTransactionResponse> getTransaction(UUID organizationId, UUID transactionId) {
        String txSql = """
                SELECT id, organization_id, transaction_type, reference_type, reference_id, notes, actor_user_id, created_at
                FROM inventory_transactions
                WHERE organization_id = ? AND id = ?;
                """;

        try {
            return Optional.ofNullable(jdbcTemplate.queryForObject(txSql, (rs, rowNum) -> {
                List<LedgerEntryDto> entries = getLedgerEntriesForTransaction(organizationId, transactionId);
                return new InventoryTransactionResponse(
                        UUID.fromString(rs.getString("id")),
                        UUID.fromString(rs.getString("organization_id")),
                        rs.getString("transaction_type"),
                        rs.getString("reference_type"),
                        rs.getString("reference_id") != null ? UUID.fromString(rs.getString("reference_id")) : null,
                        rs.getString("notes"),
                        rs.getString("actor_user_id") != null ? UUID.fromString(rs.getString("actor_user_id")) : null,
                        rs.getTimestamp("created_at").toInstant(),
                        entries
                );
            }, organizationId, transactionId));
        } catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
    }

    public List<LedgerEntryDto> getLedgerEntriesForTransaction(UUID organizationId, UUID transactionId) {
        String sql = """
                SELECT id, entry_number, product_id, warehouse_id, on_hand_delta, reserved_delta, created_at
                FROM inventory_ledger_entries
                WHERE organization_id = ? AND transaction_id = ?
                ORDER BY entry_number ASC;
                """;
        return jdbcTemplate.query(sql, (rs, rowNum) -> new LedgerEntryDto(
                UUID.fromString(rs.getString("id")),
                rs.getInt("entry_number"),
                UUID.fromString(rs.getString("product_id")),
                UUID.fromString(rs.getString("warehouse_id")),
                NumericQuantityValidator.normalize(rs.getBigDecimal("on_hand_delta")),
                NumericQuantityValidator.normalize(rs.getBigDecimal("reserved_delta")),
                rs.getTimestamp("created_at").toInstant()
        ), organizationId, transactionId);
    }

    public List<InventoryTransactionResponse> listRecentTransactions(UUID organizationId, int limit) {
        int boundedLimit = Math.max(1, Math.min(limit, 200));
        String sql = """
                SELECT id, organization_id, transaction_type, reference_type, reference_id, notes, actor_user_id, created_at
                FROM inventory_transactions
                WHERE organization_id = ?
                ORDER BY created_at DESC, id ASC
                LIMIT ?;
                """;

        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            UUID txId = UUID.fromString(rs.getString("id"));
            List<LedgerEntryDto> entries = getLedgerEntriesForTransaction(organizationId, txId);
            return new InventoryTransactionResponse(
                    txId,
                    UUID.fromString(rs.getString("organization_id")),
                    rs.getString("transaction_type"),
                    rs.getString("reference_type"),
                    rs.getString("reference_id") != null ? UUID.fromString(rs.getString("reference_id")) : null,
                    rs.getString("notes"),
                    rs.getString("actor_user_id") != null ? UUID.fromString(rs.getString("actor_user_id")) : null,
                    rs.getTimestamp("created_at").toInstant(),
                    entries
            );
        }, organizationId, boundedLimit);
    }

    /**
     * Executes read-only mathematical reconciliation comparing inventory_balances against
     * the sum of append-only ledger entries per ADR-004.
     * Obtains the authoritative observation timestamp directly from PostgreSQL within the
     * same statement and snapshot to prevent clock skew vulnerabilities.
     */
    public ReconciliationReport reconcile(UUID organizationId) {
        String sql = """
                WITH snapshot_clock AS (
                    SELECT CURRENT_TIMESTAMP AS snapshot_time
                ),
                ledger_sums AS (
                    SELECT
                        organization_id,
                        product_id,
                        warehouse_id,
                        COALESCE(SUM(on_hand_delta), 0) AS sum_on_hand,
                        COALESCE(SUM(reserved_delta), 0) AS sum_reserved
                    FROM inventory_ledger_entries
                    WHERE organization_id = ?
                    GROUP BY organization_id, product_id, warehouse_id
                ),
                reconciliation_items AS (
                    SELECT
                        COALESCE(b.product_id, l.product_id) AS product_id,
                        COALESCE(b.warehouse_id, l.warehouse_id) AS warehouse_id,
                        COALESCE(b.on_hand, 0) AS balance_on_hand,
                        COALESCE(l.sum_on_hand, 0) AS ledger_on_hand,
                        COALESCE(b.reserved, 0) AS balance_reserved,
                        COALESCE(l.sum_reserved, 0) AS ledger_reserved,
                        CASE
                            WHEN b.id IS NULL THEN 'MISSING_BALANCE_ROW'
                            WHEN l.product_id IS NULL THEN 'MISSING_LEDGER_ENTRIES'
                            WHEN b.on_hand != l.sum_on_hand OR b.reserved != l.sum_reserved THEN 'DELTA_MISMATCH'
                            ELSE 'MATCH'
                        END AS discrepancy_status
                    FROM inventory_balances b
                    FULL OUTER JOIN ledger_sums l
                      ON b.organization_id = l.organization_id
                     AND b.product_id = l.product_id
                     AND b.warehouse_id = l.warehouse_id
                    WHERE COALESCE(b.organization_id, l.organization_id) = ?
                )
                SELECT
                    c.snapshot_time,
                    r.product_id,
                    r.warehouse_id,
                    r.balance_on_hand,
                    r.ledger_on_hand,
                    r.balance_reserved,
                    r.ledger_reserved,
                    r.discrepancy_status
                FROM snapshot_clock c
                LEFT JOIN reconciliation_items r ON TRUE;
                """;

        List<ReconciliationDiscrepancy> discrepancies = new ArrayList<>();
        int totalInspected = 0;
        int matchCount = 0;
        Instant snapshotTime = null;

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, organizationId, organizationId);
        for (Map<String, Object> row : rows) {
            if (snapshotTime == null) {
                Object rawTs = row.get("snapshot_time");
                if (rawTs instanceof Timestamp ts) {
                    snapshotTime = ts.toInstant();
                } else if (rawTs instanceof OffsetDateTime odt) {
                    snapshotTime = odt.toInstant();
                } else if (rawTs instanceof Instant inst) {
                    snapshotTime = inst;
                }
            }

            UUID productId = (UUID) row.get("product_id");
            if (productId == null) {
                // Organization has zero inventory balances or ledger records
                continue;
            }

            totalInspected++;
            String status = (String) row.get("discrepancy_status");
            UUID warehouseId = (UUID) row.get("warehouse_id");
            BigDecimal balanceOnHand = toBigDecimal(row.get("balance_on_hand"));
            BigDecimal ledgerOnHand = toBigDecimal(row.get("ledger_on_hand"));
            BigDecimal balanceReserved = toBigDecimal(row.get("balance_reserved"));
            BigDecimal ledgerReserved = toBigDecimal(row.get("ledger_reserved"));

            if ("MATCH".equals(status)) {
                matchCount++;
            } else {
                discrepancies.add(new ReconciliationDiscrepancy(
                        productId,
                        warehouseId,
                        balanceOnHand,
                        ledgerOnHand,
                        balanceReserved,
                        ledgerReserved,
                        status
                ));
            }
        }

        if (snapshotTime == null) {
            snapshotTime = Instant.now();
        }

        String activeDiscrepanciesSql = """
                SELECT id, product_id, warehouse_id, status, version, last_detected_at
                FROM reconciliation_discrepancies
                WHERE organization_id = ?
                  AND status IN ('OPEN', 'ACKNOWLEDGED', 'INVESTIGATING');
                """;
        Map<String, ReconciliationReport.SnapshotActiveDiscrepancy> snapshotActiveDiscrepanciesByPosition = new HashMap<>();
        Map<UUID, ReconciliationReport.SnapshotActiveDiscrepancy> snapshotActiveDiscrepanciesById = new HashMap<>();
        Set<UUID> snapshotActiveDiscrepancyIds = new HashSet<>();
        jdbcTemplate.query(activeDiscrepanciesSql, rs -> {
            UUID discId = rs.getObject("id", UUID.class);
            UUID prodId = rs.getObject("product_id", UUID.class);
            UUID whId = rs.getObject("warehouse_id", UUID.class);
            String status = rs.getString("status");
            int version = rs.getInt("version");
            Timestamp lastDetectedTs = rs.getTimestamp("last_detected_at");
            Instant lastDetectedAt = lastDetectedTs != null ? lastDetectedTs.toInstant() : null;

            ReconciliationReport.SnapshotActiveDiscrepancy snap = new ReconciliationReport.SnapshotActiveDiscrepancy(
                    discId, prodId, whId, status, version, lastDetectedAt
            );
            snapshotActiveDiscrepancyIds.add(discId);
            snapshotActiveDiscrepanciesById.put(discId, snap);
            snapshotActiveDiscrepanciesByPosition.put(prodId + ":" + whId, snap);
        }, organizationId);

        return new ReconciliationReport(
                organizationId,
                totalInspected,
                matchCount,
                discrepancies.size(),
                discrepancies,
                snapshotTime,
                snapshotActiveDiscrepanciesByPosition,
                snapshotActiveDiscrepanciesById,
                snapshotActiveDiscrepancyIds
        );
    }

    /**
     * Inserts an inter-warehouse transfer header row.
     */
    public void insertTransfer(
            UUID id,
            UUID organizationId,
            UUID sourceWarehouseId,
            UUID destinationWarehouseId,
            String notes,
            UUID actorUserId
    ) {
        String sql = """
                INSERT INTO transfers (
                    id, organization_id, source_warehouse_id, destination_warehouse_id, notes, actor_user_id, completed_at, created_at
                ) VALUES (
                    ?, ?, ?, ?, ?, ?, NOW(), NOW()
                );
                """;
        jdbcTemplate.update(sql, id, organizationId, sourceWarehouseId, destinationWarehouseId, notes, actorUserId);
    }

    /**
     * Inserts a transfer item line row.
     */
    public void insertTransferItem(
            UUID id,
            UUID organizationId,
            UUID transferId,
            UUID productId,
            long quantity
    ) {
        insertTransferItem(id, organizationId, transferId, productId, BigDecimal.valueOf(quantity));
    }

    /**
     * Inserts a transfer item line row with fixed-scale decimal quantity.
     */
    public void insertTransferItem(
            UUID id,
            UUID organizationId,
            UUID transferId,
            UUID productId,
            BigDecimal quantity
    ) {
        String sql = """
                INSERT INTO transfer_items (
                    id, organization_id, transfer_id, product_id, quantity, created_at
                ) VALUES (
                    ?, ?, ?, ?, ?, NOW()
                );
                """;
        jdbcTemplate.update(sql, id, organizationId, transferId, productId, quantity);
    }

    /**
     * Inserts a transfer-specific append-only ledger entry with transfer_item_id and transfer_direction ('OUT' or 'IN').
     */
    public void insertTransferLedgerEntry(
            UUID entryId,
            UUID organizationId,
            UUID transactionId,
            int entryNumber,
            UUID productId,
            UUID warehouseId,
            long onHandDelta,
            long reservedDelta,
            UUID transferItemId,
            String transferDirection
    ) {
        insertTransferLedgerEntry(
                entryId, organizationId, transactionId, entryNumber, productId, warehouseId,
                BigDecimal.valueOf(onHandDelta), BigDecimal.valueOf(reservedDelta),
                transferItemId, transferDirection
        );
    }

    /**
     * Inserts a transfer-specific append-only ledger entry with fixed-scale decimal deltas.
     */
    public void insertTransferLedgerEntry(
            UUID entryId,
            UUID organizationId,
            UUID transactionId,
            int entryNumber,
            UUID productId,
            UUID warehouseId,
            BigDecimal onHandDelta,
            BigDecimal reservedDelta,
            UUID transferItemId,
            String transferDirection
    ) {
        String sql = """
                INSERT INTO inventory_ledger_entries (
                    id, organization_id, transaction_id, entry_number, product_id, warehouse_id,
                    on_hand_delta, reserved_delta, transfer_item_id, transfer_direction, created_at
                ) VALUES (
                    ?, ?, ?, ?, ?, ?,
                    ?, ?, ?, ?, NOW()
                );
                """;
        jdbcTemplate.update(
                sql,
                entryId,
                organizationId,
                transactionId,
                entryNumber,
                productId,
                warehouseId,
                onHandDelta,
                reservedDelta,
                transferItemId,
                transferDirection
        );
    }

    /**
     * Finds a transfer by ID, including its associated items and the related TRANSFER transaction ID.
     */
    public Optional<TransferResponse> findTransferById(UUID organizationId, UUID transferId) {
        String sql = """
                SELECT t.id, t.organization_id, t.source_warehouse_id, t.destination_warehouse_id,
                       t.notes, t.actor_user_id, t.created_at, t.completed_at,
                       tx.id AS transaction_id
                FROM transfers t
                LEFT JOIN inventory_transactions tx
                  ON t.organization_id = tx.organization_id
                 AND tx.reference_type = 'TRANSFER'
                 AND tx.reference_id = t.id
                WHERE t.organization_id = ? AND t.id = ?;
                """;

        try {
            return Optional.ofNullable(jdbcTemplate.queryForObject(sql, (rs, rowNum) -> {
                List<TransferItemResponse> items = getTransferItems(organizationId, transferId);
                return new TransferResponse(
                        UUID.fromString(rs.getString("id")),
                        UUID.fromString(rs.getString("organization_id")),
                        UUID.fromString(rs.getString("source_warehouse_id")),
                        UUID.fromString(rs.getString("destination_warehouse_id")),
                        rs.getString("notes"),
                        rs.getString("actor_user_id") != null ? UUID.fromString(rs.getString("actor_user_id")) : null,
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("completed_at").toInstant(),
                        rs.getString("transaction_id") != null ? UUID.fromString(rs.getString("transaction_id")) : null,
                        items
                );
            }, organizationId, transferId));
        } catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
    }

    /**
     * Retrieves all items belonging to a specific transfer.
     */
    public List<TransferItemResponse> getTransferItems(UUID organizationId, UUID transferId) {
        String sql = """
                SELECT id, product_id, quantity, created_at
                FROM transfer_items
                WHERE organization_id = ? AND transfer_id = ?
                ORDER BY created_at ASC, id ASC;
                """;
        return jdbcTemplate.query(sql, (rs, rowNum) -> new TransferItemResponse(
                UUID.fromString(rs.getString("id")),
                UUID.fromString(rs.getString("product_id")),
                NumericQuantityValidator.normalize(rs.getBigDecimal("quantity")),
                rs.getTimestamp("created_at").toInstant()
        ), organizationId, transferId);
    }

    /**
     * Lists recent transfers for an organization, optionally filtered by warehouse.
     */
    public List<TransferResponse> listRecentTransfers(UUID organizationId, UUID warehouseId, int limit) {
        int boundedLimit = Math.max(1, Math.min(limit, 200));
        String sql;
        List<Object> params = new ArrayList<>();
        params.add(organizationId);

        if (warehouseId != null) {
            sql = """
                    SELECT t.id, t.organization_id, t.source_warehouse_id, t.destination_warehouse_id,
                           t.notes, t.actor_user_id, t.created_at, t.completed_at,
                           (SELECT tx.id FROM inventory_transactions tx
                            WHERE tx.organization_id = t.organization_id
                              AND tx.reference_type = 'TRANSFER'
                              AND tx.reference_id = t.id
                            ORDER BY tx.created_at ASC
                            LIMIT 1) AS transaction_id
                    FROM transfers t
                    WHERE t.organization_id = ?
                      AND (t.source_warehouse_id = ? OR t.destination_warehouse_id = ?)
                    ORDER BY t.created_at DESC, t.id ASC
                    LIMIT ?;
                    """;
            params.add(warehouseId);
            params.add(warehouseId);
            params.add(boundedLimit);
        } else {
            sql = """
                    SELECT t.id, t.organization_id, t.source_warehouse_id, t.destination_warehouse_id,
                           t.notes, t.actor_user_id, t.created_at, t.completed_at,
                           (SELECT tx.id FROM inventory_transactions tx
                            WHERE tx.organization_id = t.organization_id
                              AND tx.reference_type = 'TRANSFER'
                              AND tx.reference_id = t.id
                            ORDER BY tx.created_at ASC
                            LIMIT 1) AS transaction_id
                    FROM transfers t
                    WHERE t.organization_id = ?
                    ORDER BY t.created_at DESC, t.id ASC
                    LIMIT ?;
                    """;
            params.add(boundedLimit);
        }

        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            UUID xferId = UUID.fromString(rs.getString("id"));
            List<TransferItemResponse> items = getTransferItems(organizationId, xferId);
            return new TransferResponse(
                    xferId,
                    UUID.fromString(rs.getString("organization_id")),
                    UUID.fromString(rs.getString("source_warehouse_id")),
                    UUID.fromString(rs.getString("destination_warehouse_id")),
                    rs.getString("notes"),
                    rs.getString("actor_user_id") != null ? UUID.fromString(rs.getString("actor_user_id")) : null,
                    rs.getTimestamp("created_at").toInstant(),
                    rs.getTimestamp("completed_at").toInstant(),
                    rs.getString("transaction_id") != null ? UUID.fromString(rs.getString("transaction_id")) : null,
                    items
            );
        }, params.toArray());
    }

    public record DetailedLedgerEntry(
            UUID id,
            int entryNumber,
            UUID productId,
            UUID warehouseId,
            BigDecimal onHandDelta,
            BigDecimal reservedDelta,
            UUID transferItemId,
            String transferDirection,
            Instant createdAt
    ) {}

    public List<DetailedLedgerEntry> getDetailedLedgerEntriesForTransaction(UUID organizationId, UUID transactionId) {
        String sql = """
                SELECT id, entry_number, product_id, warehouse_id, on_hand_delta, reserved_delta,
                       transfer_item_id, transfer_direction, created_at
                FROM inventory_ledger_entries
                WHERE organization_id = ? AND transaction_id = ?
                ORDER BY entry_number ASC;
                """;
        return jdbcTemplate.query(sql, (rs, rowNum) -> new DetailedLedgerEntry(
                UUID.fromString(rs.getString("id")),
                rs.getInt("entry_number"),
                UUID.fromString(rs.getString("product_id")),
                UUID.fromString(rs.getString("warehouse_id")),
                NumericQuantityValidator.normalize(rs.getBigDecimal("on_hand_delta")),
                NumericQuantityValidator.normalize(rs.getBigDecimal("reserved_delta")),
                rs.getString("transfer_item_id") != null ? UUID.fromString(rs.getString("transfer_item_id")) : null,
                rs.getString("transfer_direction"),
                rs.getTimestamp("created_at").toInstant()
        ), organizationId, transactionId);
    }

    public List<LockedProductPolicy> lockAndGetProductPolicies(UUID organizationId, List<UUID> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<UUID> sorted = new ArrayList<>(new HashSet<>(productIds));
        Collections.sort(sorted);
        String inSql = String.join(",", Collections.nCopies(sorted.size(), "?"));
        String sql = "SELECT id, sku, active, allow_fractional FROM products WHERE organization_id = ? AND id IN ("
                + inSql + ") ORDER BY id ASC FOR SHARE";

        List<Object> params = new ArrayList<>();
        params.add(organizationId);
        params.addAll(sorted);

        return jdbcTemplate.query(sql, (rs, rowNum) -> new LockedProductPolicy(
                UUID.fromString(rs.getString("id")),
                rs.getString("sku"),
                rs.getBoolean("active"),
                rs.getBoolean("allow_fractional")
        ), params.toArray());
    }

    public List<InventoryBalance> lockAndGetExistingBalancesForWarehouses(
            UUID organizationId,
            List<UUID> productIds,
            UUID warehouseId1,
            UUID warehouseId2
    ) {
        if (productIds == null || productIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<UUID> sortedProducts = new ArrayList<>(new HashSet<>(productIds));
        Collections.sort(sortedProducts);
        String inSql = String.join(",", Collections.nCopies(sortedProducts.size(), "?"));

        String sql = "SELECT id, organization_id, product_id, warehouse_id, on_hand, reserved, updated_at "
                + "FROM inventory_balances "
                + "WHERE organization_id = ? AND product_id IN (" + inSql + ") AND warehouse_id IN (?, ?) "
                + "ORDER BY product_id ASC, warehouse_id ASC FOR UPDATE";

        List<Object> params = new ArrayList<>();
        params.add(organizationId);
        params.addAll(sortedProducts);
        params.add(warehouseId1);
        params.add(warehouseId2);

        return jdbcTemplate.query(sql, new InventoryBalanceRowMapper(), params.toArray());
    }

    public record LockedWarehouseInfo(UUID id, String code, boolean active) {}
    public record LockedProductInfo(UUID id, String sku, boolean active) {}
    public record LockedProductPolicy(UUID id, String sku, boolean active, boolean allowFractional) {}

    public Optional<LockedProductPolicy> lockProductForInventory(UUID organizationId, UUID productId) {
        String sql = "SELECT id, sku, active, allow_fractional FROM products WHERE organization_id = ? AND id = ? FOR SHARE";
        List<LockedProductPolicy> rows = jdbcTemplate.query(sql, (rs, rowNum) -> new LockedProductPolicy(
                UUID.fromString(rs.getString("id")),
                rs.getString("sku"),
                rs.getBoolean("active"),
                rs.getBoolean("allow_fractional")
        ), organizationId, productId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /**
     * Acquires shared locks (FOR SHARE) on warehouses in strictly canonical ascending ID order.
     * Prevents concurrent deactivations from proceeding while permitting other transfers.
     */
    public List<LockedWarehouseInfo> lockAndGetWarehouses(UUID organizationId, UUID warehouseId1, UUID warehouseId2) {
        List<UUID> sorted = new ArrayList<>(List.of(warehouseId1, warehouseId2));
        Collections.sort(sorted);
        String sql = """
                SELECT id, code, active
                FROM warehouses
                WHERE organization_id = ? AND id IN (?, ?)
                ORDER BY id ASC
                FOR SHARE;
                """;
        return jdbcTemplate.query(sql, (rs, rowNum) -> new LockedWarehouseInfo(
                UUID.fromString(rs.getString("id")),
                rs.getString("code"),
                rs.getBoolean("active")
        ), organizationId, sorted.get(0), sorted.get(1));
    }

    /**
     * Acquires shared locks (FOR SHARE) on products in strictly canonical ascending ID order.
     * Prevents concurrent deactivations from proceeding while permitting other transfers.
     */
    public List<LockedProductInfo> lockAndGetProducts(UUID organizationId, List<UUID> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<UUID> sorted = new ArrayList<>(new HashSet<>(productIds));
        Collections.sort(sorted);
        String inSql = String.join(",", Collections.nCopies(sorted.size(), "?"));
        String sql = "SELECT id, sku, active FROM products WHERE organization_id = ? AND id IN (" + inSql + ") ORDER BY id ASC FOR SHARE";

        List<Object> params = new ArrayList<>();
        params.add(organizationId);
        params.addAll(sorted);

        return jdbcTemplate.query(sql, (rs, rowNum) -> new LockedProductInfo(
                UUID.fromString(rs.getString("id")),
                rs.getString("sku"),
                rs.getBoolean("active")
        ), params.toArray());
    }

    private static class InventoryBalanceRowMapper implements RowMapper<InventoryBalance> {
        @Override
        public InventoryBalance mapRow(ResultSet rs, int rowNum) throws SQLException {
            UUID id = UUID.fromString(rs.getString("id"));
            UUID orgId = UUID.fromString(rs.getString("organization_id"));
            UUID prodId = UUID.fromString(rs.getString("product_id"));
            UUID whId = UUID.fromString(rs.getString("warehouse_id"));
            BigDecimal onHand = NumericQuantityValidator.normalize(rs.getBigDecimal("on_hand"));
            BigDecimal reserved = NumericQuantityValidator.normalize(rs.getBigDecimal("reserved"));

            InventoryBalance balance = new InventoryBalance(orgId, prodId, whId, onHand, reserved);
            // Reflect the persisted DB ID
            try {
                var idField = InventoryBalance.class.getDeclaredField("id");
                idField.setAccessible(true);
                idField.set(balance, id);
            } catch (Exception ignored) {}

            return balance;
        }
    }

    private static BigDecimal toBigDecimal(Object raw) {
        if (raw == null) {
            return BigDecimal.ZERO;
        }
        if (raw instanceof BigDecimal bd) {
            return NumericQuantityValidator.normalize(bd);
        }
        return NumericQuantityValidator.normalize(new BigDecimal(raw.toString()));
    }
}
