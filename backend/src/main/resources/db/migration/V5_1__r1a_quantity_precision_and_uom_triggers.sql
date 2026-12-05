-- ============================================================================
-- STOCKGUARD — V5.1 R1A Quantity Precision & Product UOM Immutability Triggers
-- Reference: docs/plans/r1a/R1A_MIGRATION_PLAN.md §3, ADR-015, ADR-003
-- Executed as OWNER_DB_USER (stockguard_owner)
-- ============================================================================

-- ----------------------------------------------------------------------------
-- 1. Prevent Mutating base_uom or allow_fractional After History Exists
-- ----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION prevent_used_product_uom_or_fractional_change()
RETURNS trigger AS $$
BEGIN
    IF NEW.base_uom IS DISTINCT FROM OLD.base_uom
       OR NEW.allow_fractional IS DISTINCT FROM OLD.allow_fractional THEN
        IF EXISTS (
            SELECT 1
            FROM inventory_ledger_entries
            WHERE organization_id = NEW.organization_id
              AND product_id = NEW.id
            LIMIT 1
        ) OR EXISTS (
            SELECT 1
            FROM order_items
            WHERE organization_id = NEW.organization_id
              AND product_id = NEW.id
            LIMIT 1
        ) OR EXISTS (
            SELECT 1
            FROM inventory_balances
            WHERE organization_id = NEW.organization_id
              AND product_id = NEW.id
            LIMIT 1
        ) OR EXISTS (
            SELECT 1
            FROM transfer_items
            WHERE organization_id = NEW.organization_id
              AND product_id = NEW.id
            LIMIT 1
        ) OR EXISTS (
            SELECT 1
            FROM reservation_allocations
            WHERE organization_id = NEW.organization_id
              AND product_id = NEW.id
            LIMIT 1
        ) OR EXISTS (
            SELECT 1
            FROM reconciliation_discrepancies
            WHERE organization_id = NEW.organization_id
              AND product_id = NEW.id
            LIMIT 1
        ) THEN
            RAISE EXCEPTION 'Product % (org %) cannot modify base_uom or allow_fractional after balance, ledger, transfer, order, reservation, or discrepancy history exists.',
                NEW.id, NEW.organization_id
                USING ERRCODE = '23001';
        END IF;
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_prevent_used_product_uom_or_fractional_change
    BEFORE UPDATE OF base_uom, allow_fractional ON products
    FOR EACH ROW
    EXECUTE FUNCTION prevent_used_product_uom_or_fractional_change();

-- ----------------------------------------------------------------------------
-- 2. Enforce Discrete Whole-Number Quantities Unless Product Allows Fractions
-- ----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION enforce_product_fractional_quantity_policy()
RETURNS trigger AS $$
DECLARE
    v_allow_fractional BOOLEAN;
BEGIN
    IF TG_TABLE_NAME = 'products' THEN
        IF NOT NEW.allow_fractional AND NEW.reorder_threshold <> trunc(NEW.reorder_threshold) THEN
            RAISE EXCEPTION 'Fractional reorder_threshold (%) is prohibited for discrete product %.',
                NEW.reorder_threshold, NEW.id
                USING ERRCODE = '23514';
        END IF;
        RETURN NEW;
    END IF;

    -- Acquire FOR SHARE on the parent product to serialize against concurrent
    -- allow_fractional toggles on previously unused SKUs.
    SELECT allow_fractional
    INTO v_allow_fractional
    FROM products
    WHERE organization_id = NEW.organization_id
      AND id = NEW.product_id
    FOR SHARE;

    -- If parent product does not exist in this org, let FK constraints fail
    -- with SQLSTATE 23503 rather than masking it as a precision error.
    IF v_allow_fractional IS NOT FALSE THEN
        RETURN NEW;
    END IF;

    IF TG_TABLE_NAME = 'inventory_balances' THEN
        IF NEW.on_hand <> trunc(NEW.on_hand) OR NEW.reserved <> trunc(NEW.reserved) THEN
            RAISE EXCEPTION 'Fractional quantity (on_hand=%, reserved=%) is prohibited for discrete product % in inventory_balances.',
                NEW.on_hand, NEW.reserved, NEW.product_id
                USING ERRCODE = '23514';
        END IF;
    ELSIF TG_TABLE_NAME = 'inventory_ledger_entries' THEN
        IF NEW.on_hand_delta <> trunc(NEW.on_hand_delta) OR NEW.reserved_delta <> trunc(NEW.reserved_delta) THEN
            RAISE EXCEPTION 'Fractional delta (on_hand_delta=%, reserved_delta=%) is prohibited for discrete product % in inventory_ledger_entries.',
                NEW.on_hand_delta, NEW.reserved_delta, NEW.product_id
                USING ERRCODE = '23514';
        END IF;
    ELSIF TG_TABLE_NAME = 'order_items' THEN
        IF NEW.quantity <> trunc(NEW.quantity) THEN
            RAISE EXCEPTION 'Fractional quantity (%) is prohibited for discrete product % in order_items.',
                NEW.quantity, NEW.product_id
                USING ERRCODE = '23514';
        END IF;
    ELSIF TG_TABLE_NAME = 'reservation_allocations' THEN
        IF NEW.quantity <> trunc(NEW.quantity) THEN
            RAISE EXCEPTION 'Fractional quantity (%) is prohibited for discrete product % in reservation_allocations.',
                NEW.quantity, NEW.product_id
                USING ERRCODE = '23514';
        END IF;
    ELSIF TG_TABLE_NAME = 'transfer_items' THEN
        IF NEW.quantity <> trunc(NEW.quantity) THEN
            RAISE EXCEPTION 'Fractional quantity (%) is prohibited for discrete product % in transfer_items.',
                NEW.quantity, NEW.product_id
                USING ERRCODE = '23514';
        END IF;
    ELSIF TG_TABLE_NAME = 'reconciliation_discrepancies' THEN
        IF NEW.observed_balance_on_hand <> trunc(NEW.observed_balance_on_hand)
           OR NEW.observed_ledger_on_hand <> trunc(NEW.observed_ledger_on_hand)
           OR NEW.observed_balance_reserved <> trunc(NEW.observed_balance_reserved)
           OR NEW.observed_ledger_reserved <> trunc(NEW.observed_ledger_reserved) THEN
            RAISE EXCEPTION 'Fractional observed discrepancy quantity is prohibited for discrete product % in reconciliation_discrepancies.',
                NEW.product_id
                USING ERRCODE = '23514';
        END IF;
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_products_enforce_fractional_reorder_threshold
    BEFORE INSERT OR UPDATE OF allow_fractional, reorder_threshold ON products
    FOR EACH ROW
    EXECUTE FUNCTION enforce_product_fractional_quantity_policy();

CREATE TRIGGER trg_inventory_balances_enforce_fractional_quantity
    BEFORE INSERT OR UPDATE OF on_hand, reserved ON inventory_balances
    FOR EACH ROW
    EXECUTE FUNCTION enforce_product_fractional_quantity_policy();

CREATE TRIGGER trg_inventory_ledger_entries_enforce_fractional_quantity
    BEFORE INSERT OR UPDATE OF on_hand_delta, reserved_delta ON inventory_ledger_entries
    FOR EACH ROW
    EXECUTE FUNCTION enforce_product_fractional_quantity_policy();

CREATE TRIGGER trg_order_items_enforce_fractional_quantity
    BEFORE INSERT OR UPDATE OF quantity ON order_items
    FOR EACH ROW
    EXECUTE FUNCTION enforce_product_fractional_quantity_policy();

CREATE TRIGGER trg_reservation_allocations_enforce_fractional_quantity
    BEFORE INSERT OR UPDATE OF quantity ON reservation_allocations
    FOR EACH ROW
    EXECUTE FUNCTION enforce_product_fractional_quantity_policy();

CREATE TRIGGER trg_transfer_items_enforce_fractional_quantity
    BEFORE INSERT OR UPDATE OF quantity ON transfer_items
    FOR EACH ROW
    EXECUTE FUNCTION enforce_product_fractional_quantity_policy();

CREATE TRIGGER trg_reconciliation_discrepancies_enforce_fractional_quantity
    BEFORE INSERT OR UPDATE OF observed_balance_on_hand, observed_ledger_on_hand, observed_balance_reserved, observed_ledger_reserved ON reconciliation_discrepancies
    FOR EACH ROW
    EXECUTE FUNCTION enforce_product_fractional_quantity_policy();
