-- ============================================================================
-- STOCKGUARD — V5 R1A Schema Evolution, Decimal Quantities, UOM, Org Settings & Idempotency
-- Reference: docs/plans/r1a/R1A_MIGRATION_PLAN.md §2, ADR-015, ADR-007
-- Executed as OWNER_DB_USER (stockguard_owner)
-- ============================================================================

-- ----------------------------------------------------------------------------
-- 0. Preflight Verification (Orders Active External Reference Uniqueness)
-- ----------------------------------------------------------------------------
DO $$
DECLARE
    v_dup_count INTEGER;
BEGIN
    SELECT COUNT(*)
    INTO v_dup_count
    FROM (
        SELECT organization_id, external_order_reference
        FROM orders
        WHERE external_order_reference IS NOT NULL
          AND status <> 'CANCELLED'
        GROUP BY organization_id, external_order_reference
        HAVING COUNT(*) > 1
    ) dups;

    IF v_dup_count > 0 THEN
        RAISE EXCEPTION 'Cannot apply V5 migration: found % duplicate active (organization_id, external_order_reference) group(s) in orders.',
            v_dup_count;
    END IF;
END $$;

-- ----------------------------------------------------------------------------
-- 1. Organizations: Default Currency & Timezone
--    Pre-existing V1-V4 rows retain 'USD' (preserving historical currency
--    assumptions) and 'Asia/Kolkata'; new organizations default to 'INR'.
-- ----------------------------------------------------------------------------
ALTER TABLE organizations
    ADD COLUMN default_currency VARCHAR(3),
    ADD COLUMN timezone VARCHAR(64);

UPDATE organizations
SET default_currency = COALESCE(default_currency, 'USD'),
    timezone = COALESCE(timezone, 'Asia/Kolkata');

ALTER TABLE organizations
    ALTER COLUMN default_currency SET NOT NULL,
    ALTER COLUMN default_currency SET DEFAULT 'INR',
    ALTER COLUMN timezone SET NOT NULL,
    ALTER COLUMN timezone SET DEFAULT 'Asia/Kolkata',
    ADD CONSTRAINT chk_organizations_default_currency_iso
        CHECK (length(default_currency) = 3 AND default_currency = upper(default_currency)),
    ADD CONSTRAINT chk_organizations_timezone_nonblank
        CHECK (length(trim(timezone)) > 0);

-- ----------------------------------------------------------------------------
-- 2. Products: Base UOM, Fractional Policy & Reorder Threshold
-- ----------------------------------------------------------------------------
ALTER TABLE products
    ADD COLUMN base_uom VARCHAR(20) NOT NULL DEFAULT 'UNIT',
    ADD COLUMN allow_fractional BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN reorder_threshold NUMERIC(19, 4) NOT NULL DEFAULT 0.0000,
    ADD CONSTRAINT chk_products_base_uom
        CHECK (base_uom IN ('UNIT', 'PCS', 'BOX', 'CARTON', 'CASE', 'PACK', 'KG', 'G', 'L', 'ML', 'M')),
    ADD CONSTRAINT chk_products_reorder_threshold_non_negative
        CHECK (reorder_threshold >= 0);

-- ----------------------------------------------------------------------------
-- 3. Order Items: Immutable UOM Snapshot & Decimal Quantity Widening
-- ----------------------------------------------------------------------------
ALTER TABLE order_items
    ADD COLUMN uom_snapshot VARCHAR(20) NOT NULL DEFAULT 'UNIT',
    ALTER COLUMN quantity TYPE NUMERIC(19, 4) USING quantity::NUMERIC(19, 4),
    ADD CONSTRAINT chk_order_items_uom_snapshot
        CHECK (uom_snapshot IN ('UNIT', 'PCS', 'BOX', 'CARTON', 'CASE', 'PACK', 'KG', 'G', 'L', 'ML', 'M'));

-- ----------------------------------------------------------------------------
-- 4. Orders: Active External Reference Partial Unique Index
-- ----------------------------------------------------------------------------
CREATE UNIQUE INDEX uq_orders_external_ref_active
    ON orders (organization_id, external_order_reference)
    WHERE external_order_reference IS NOT NULL AND status <> 'CANCELLED';

-- ----------------------------------------------------------------------------
-- 5. Reservations: Replace Per-Order Unique Constraint with Active Partial Index
--    Supports release/expiration followed by re-reservation on PENDING orders.
-- ----------------------------------------------------------------------------
ALTER TABLE reservations
    DROP CONSTRAINT uq_reservations_org_order;

CREATE UNIQUE INDEX uq_reservations_active_per_order
    ON reservations (organization_id, order_id)
    WHERE status = 'ACTIVE';

-- ----------------------------------------------------------------------------
-- 6. Lossless Decimal Quantity Widening (BIGINT -> NUMERIC(19, 4))
-- ----------------------------------------------------------------------------
ALTER TABLE inventory_balances
    ALTER COLUMN on_hand TYPE NUMERIC(19, 4) USING on_hand::NUMERIC(19, 4),
    ALTER COLUMN on_hand SET DEFAULT 0.0000,
    ALTER COLUMN reserved TYPE NUMERIC(19, 4) USING reserved::NUMERIC(19, 4),
    ALTER COLUMN reserved SET DEFAULT 0.0000;

ALTER TABLE inventory_ledger_entries
    ALTER COLUMN on_hand_delta TYPE NUMERIC(19, 4) USING on_hand_delta::NUMERIC(19, 4),
    ALTER COLUMN on_hand_delta SET DEFAULT 0.0000,
    ALTER COLUMN reserved_delta TYPE NUMERIC(19, 4) USING reserved_delta::NUMERIC(19, 4),
    ALTER COLUMN reserved_delta SET DEFAULT 0.0000;

ALTER TABLE reservation_allocations
    ALTER COLUMN quantity TYPE NUMERIC(19, 4) USING quantity::NUMERIC(19, 4);

ALTER TABLE transfer_items
    ALTER COLUMN quantity TYPE NUMERIC(19, 4) USING quantity::NUMERIC(19, 4);

ALTER TABLE reconciliation_discrepancies
    ALTER COLUMN observed_balance_on_hand TYPE NUMERIC(19, 4) USING observed_balance_on_hand::NUMERIC(19, 4),
    ALTER COLUMN observed_balance_on_hand SET DEFAULT 0.0000,
    ALTER COLUMN observed_ledger_on_hand TYPE NUMERIC(19, 4) USING observed_ledger_on_hand::NUMERIC(19, 4),
    ALTER COLUMN observed_ledger_on_hand SET DEFAULT 0.0000,
    ALTER COLUMN observed_balance_reserved TYPE NUMERIC(19, 4) USING observed_balance_reserved::NUMERIC(19, 4),
    ALTER COLUMN observed_balance_reserved SET DEFAULT 0.0000,
    ALTER COLUMN observed_ledger_reserved TYPE NUMERIC(19, 4) USING observed_ledger_reserved::NUMERIC(19, 4),
    ALTER COLUMN observed_ledger_reserved SET DEFAULT 0.0000;

-- ----------------------------------------------------------------------------
-- 7. Idempotency Records: Two-Tier Replay / Tombstone Lifecycle & Purge Indexes
-- ----------------------------------------------------------------------------
ALTER TABLE idempotency_records
    ADD COLUMN state VARCHAR(24) NOT NULL DEFAULT 'IN_PROGRESS',
    ADD COLUMN resource_id UUID,
    ADD COLUMN tombstone_expires_at TIMESTAMPTZ;

UPDATE idempotency_records
SET state = CASE
        WHEN response_status IS NOT NULL THEN 'COMPLETED'
        ELSE 'IN_PROGRESS'
    END,
    tombstone_expires_at = CASE
        WHEN response_status IS NOT NULL THEN expires_at + INTERVAL '358 days'
        ELSE created_at + INTERVAL '365 days'
    END;

ALTER TABLE idempotency_records
    ALTER COLUMN tombstone_expires_at SET NOT NULL,
    ALTER COLUMN tombstone_expires_at SET DEFAULT (CURRENT_TIMESTAMP + INTERVAL '365 days'),
    DROP CONSTRAINT chk_idempotency_records_response_pair,
    ADD CONSTRAINT chk_idempotency_records_state
        CHECK (state IN ('IN_PROGRESS', 'COMPLETED', 'EXPIRED_TOMBSTONE')),
    ADD CONSTRAINT chk_idempotency_records_response_pair
        CHECK (
            (state = 'IN_PROGRESS' AND response_status IS NULL AND response_body IS NULL)
            OR (state = 'COMPLETED' AND response_status IS NOT NULL AND response_body IS NOT NULL)
            OR (state = 'EXPIRED_TOMBSTONE' AND response_status IS NOT NULL AND response_body IS NULL)
        );

DROP INDEX IF EXISTS idx_idempotency_cleanup;

CREATE INDEX idx_idempotency_replay_prune
    ON idempotency_records (expires_at)
    WHERE state = 'COMPLETED';

CREATE INDEX idx_idempotency_tombstone_purge
    ON idempotency_records (tombstone_expires_at);
