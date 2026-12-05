# STOCKGUARD — R1A Database Migration & Data-Integrity Plan

| Field | Value |
|---|---|
| **Status** | Migration Blueprint (Pre-SQL Authoring) |
| **Target Engine** | PostgreSQL 16 (`OWNER_DB_USER` runs Flyway; `APP_DB_USER` executes runtime DML) |
| **Baseline Schema** | `V1__create_initial_schema.sql`, `V2__enforce_append_only_ledgers.sql`, `V3__create_auth_and_session_tables.sql`, `V4__create_reconciliation_discrepancies.sql` |
| **Authoritative Reference** | [ENGINEERING_BLUEPRINT.md §4](../../architecture/ENGINEERING_BLUEPRINT.md#4-database-and-data-integrity) · [ADR-015](../../architecture/adr/ADR-015-decimal-quantities-uom-currency-timezone.md) |

> [!CAUTION]
> **R1B Boundary Reservation:** Migration numbers `V5` and `V5.1` (valid Flyway minor versioning) are allocated strictly to R1A, reserving **`V6`** cleanly for R1B procurement, invitations, and transactional email outbox as referenced in [ENGINEERING_BLUEPRINT.md](../../architecture/ENGINEERING_BLUEPRINT.md#L100). No SQL migration files are created in this planning phase.

---

## 1. Migration Sequence Summary

| Version | Script Name (Proposed) | Purpose | Existing Data Impact |
|---|---|---|---|
| **`V5`** | `V5__r1a_decimal_uom_org_settings_and_idempotency.sql` | Add org `default_currency`/`timezone`, product `base_uom`/`allow_fractional`/`reorder_threshold`, order-item `uom_snapshot`; widen all `BIGINT` stock/reconciliation cols to `NUMERIC(19,4)`; add `idempotency_records` `state`/`resource_id`/`tombstone_expires_at` + constraints; replace `uq_reservations_org_order` with partial `ACTIVE` unique index; add `uq_orders_external_ref_active`. | Zero data loss (`BIGINT N → NUMERIC(19,4) N.0000`; existing orgs `'USD'` & `'Asia/Kolkata'`; existing products `'UNIT'` & `FALSE`). |
| **`V5.1`** | `V5_1__r1a_quantity_precision_and_uom_triggers.sql` | Install PL/pgSQL trigger functions `prevent_used_product_uom_or_fractional_change()` and `enforce_product_fractional_quantity_policy()` across catalog, balance, ledger, order, reservation, transfer, and discrepancy tables. | Validates existing `V1`–`V4` integer rows seamlessly (`trunc(val) = val` satisfied for all widened `BIGINT`s). |

---

## 2. Detailed Specification — Migration `V5`

### 2.1 Tables & Columns Affected

| Table | Change Description & Constraints | Backfill Strategy (Pre-Existing Rows) |
|---|---|---|
| **`organizations`** | Add `default_currency VARCHAR(3) NOT NULL DEFAULT 'INR'` + `CHECK (length(default_currency) = 3 AND default_currency = upper(default_currency))`.<br>Add `timezone VARCHAR(64) NOT NULL DEFAULT 'Asia/Kolkata'` + `CHECK (length(trim(timezone)) > 0)`. | Update pre-existing rows created under `V1`–`V4` cleanly to `default_currency = 'USD'` (preserving historic `V1:185` USD assumption cleanly) before setting new-org default `'INR'`; `timezone` backfills `'Asia/Kolkata'` (or configurable seed). |
| **`products`** | Add `base_uom VARCHAR(20) NOT NULL DEFAULT 'UNIT'` + `CHECK (base_uom IN ('UNIT','PCS','BOX','CARTON','CASE','PACK','KG','G','L','ML','M'))`.<br>Add `allow_fractional BOOLEAN NOT NULL DEFAULT FALSE`.<br>Add `reorder_threshold NUMERIC(19,4) NOT NULL DEFAULT 0.0000` + `CHECK (reorder_threshold >= 0)`. | Pre-existing products backfill cleanly with `('UNIT', FALSE, 0.0000)`. |
| **`order_items`** | Add `uom_snapshot VARCHAR(20) NOT NULL DEFAULT 'UNIT'` + `CHECK (uom_snapshot IN ('UNIT','PCS','BOX','CARTON','CASE','PACK','KG','G','L','ML','M'))`. | Pre-existing order items receive `'UNIT'`, matching their historical product `base_uom`. |
| **`orders`** | Drop no columns. Add partial unique index:<br>`CREATE UNIQUE INDEX uq_orders_external_ref_active ON orders (organization_id, external_order_reference) WHERE external_order_reference IS NOT NULL AND status != 'CANCELLED';` | Pre-migration preflight verifies zero existing duplicate active `(organization_id, external_order_reference)` rows exist; if duplicate test data exists in dev, fail fast with clear diagnostic before DDL. |
| **`reservations`** | `ALTER TABLE reservations DROP CONSTRAINT uq_reservations_org_order;`<br>`CREATE UNIQUE INDEX uq_reservations_active_per_order ON reservations (organization_id, order_id) WHERE status = 'ACTIVE';` | Guaranteed conflict-free because prior `uq_reservations_org_order` allowed at most 1 row of any status per `(org, order)`. |
| **`inventory_balances`** | `ALTER COLUMN on_hand TYPE NUMERIC(19,4)`, `ALTER COLUMN reserved TYPE NUMERIC(19,4)`. Existing `CHECK` constraints (`on_hand >= 0`, `reserved >= 0`, `reserved <= on_hand`) remain valid. | PostgreSQL widens `BIGINT` (`N`) to `NUMERIC(19,4)` (`N.0000`) automatically in-place without rounding. |
| **`inventory_ledger_entries`** | `ALTER COLUMN on_hand_delta TYPE NUMERIC(19,4)`, `ALTER COLUMN reserved_delta TYPE NUMERIC(19,4)`. Existing non-zero and transfer direction checks remain valid (`!= 0`, `< 0`, `> 0`). | Lossless widening `N → N.0000`; `SUM(on_hand_delta)` & `SUM(reserved_delta)` parity preserved identically. |
| **`order_items`** | `ALTER COLUMN quantity TYPE NUMERIC(19,4)` (`CHECK (quantity > 0)`). | Lossless widening `N → N.0000`. |
| **`reservation_allocations`** | `ALTER COLUMN quantity TYPE NUMERIC(19,4)` (`CHECK (quantity > 0)`). | Lossless widening `N → N.0000`. |
| **`transfer_items`** | `ALTER COLUMN quantity TYPE NUMERIC(19,4)` (`CHECK (quantity > 0)`). | Lossless widening `N → N.0000`. |
| **`reconciliation_discrepancies`** (`V4`) | `ALTER COLUMN observed_balance_on_hand`, `observed_ledger_on_hand`, `observed_balance_reserved`, `observed_ledger_reserved` `TYPE NUMERIC(19,4)`. | Lossless widening `N → N.0000`. |
| **`idempotency_records`** | Add `state VARCHAR(24) NOT NULL DEFAULT 'IN_PROGRESS'` (`CHECK (state IN ('IN_PROGRESS','COMPLETED','EXPIRED_TOMBSTONE'))`).<br>Add `resource_id UUID`, `tombstone_expires_at TIMESTAMPTZ`.<br>Replace `chk_idempotency_records_response_pair` (`V1:343`) so `IN_PROGRESS` has `(status IS NULL AND body IS NULL)`, `COMPLETED` has `(status IS NOT NULL AND body IS NOT NULL)`, and `EXPIRED_TOMBSTONE` has `(status IS NOT NULL AND body IS NULL)`.<br>Add index `(tombstone_expires_at)` + `(expires_at) WHERE state = 'COMPLETED'`. | Backfill existing rows cleanly: rows with `response_status IS NOT NULL` get `state = 'COMPLETED'`, `tombstone_expires_at = expires_at + INTERVAL '358 days'`; rows with `response_status IS NULL` get `state = 'IN_PROGRESS'`, `tombstone_expires_at = created_at + INTERVAL '365 days'`; enforce `tombstone_expires_at NOT NULL` afterward. |

### 2.2 Locking, Downtime & Rollback Strategy (`V5`)
- **Locking Impact:** `ALTER TABLE ... ALTER COLUMN ... TYPE NUMERIC(19,4)` acquires `ACCESS EXCLUSIVE` locks and rewrites affected tables in PostgreSQL 16 (since physical binary storage changes from 8-byte `int8` to variable-length `numeric`). During production deploy (`docker-compose.prod.yml` single app container restart via `release-runbook.md`), Flyway runs on startup before Tomcat opens traffic ports; on large databases (`>10M` ledger rows), run during a scheduled maintenance window.
- **Scale & Overflow Behavior:** PostgreSQL `NUMERIC(19,4)` accepts up to 15 integer digits (`999,999,999,999,999.9999`); however, **PostgreSQL silently rounds 5+ fractional digits if bound directly** — hence mandatory pre-DB rejection in `NumericQuantityValidator` (`stripTrailingZeros().scale() <= 4`).
- **Rollback / Forward Recovery:** Never downgrade `V5` blindly via ad-hoc `DELETE FROM flyway_schema_history`. Pre-release `scripts/backup-db.sh` snapshot (`pg_dump -Fc`) provides deterministic full restore via `scripts/restore-db.sh` per R1A Release Gate. If forward-fixing, patch via `V5.2` additive migration.

---

## 3. Detailed Specification — Migration `V5.1` (Database Triggers)

Because existing [ProductService.java](file:///C:/Users/arnav/Dev/Projects/Project%205/stockguard-reconstructed-candidate/backend/src/main/java/com/stockguard/product/service/ProductService.java#L22-L77) and `DemoEnvironmentSeeder` write via Spring Data JPA `ProductRepository` (not JDBC services), database triggers close JPA and direct-SQL bypasses:

1. **`trg_prevent_used_product_uom_or_fractional_change` (`BEFORE UPDATE OF base_uom, allow_fractional ON products FOR EACH ROW`):**
   - When `NEW.base_uom IS DISTINCT FROM OLD.base_uom OR NEW.allow_fractional IS DISTINCT FROM OLD.allow_fractional`:
   - Check `EXISTS (SELECT 1 FROM inventory_ledger_entries WHERE organization_id = NEW.organization_id AND product_id = NEW.id LIMIT 1) OR EXISTS (SELECT 1 FROM order_items WHERE organization_id = NEW.organization_id AND product_id = NEW.id LIMIT 1) OR EXISTS (SELECT 1 FROM inventory_balances WHERE organization_id = NEW.organization_id AND product_id = NEW.id LIMIT 1)`.
   - Raise SQLSTATE `restrict_violation` (`P0001` / `23001`) rejecting immutable UOM/precision mutation (`409` / error).
2. **`trg_enforce_product_fractional_quantity` (`BEFORE INSERT OR UPDATE`):**
   - Installed on `products` (checks `NEW.reorder_threshold`: if `NEW.allow_fractional = FALSE`, requires `NEW.reorder_threshold = trunc(NEW.reorder_threshold)`), plus child quantity tables: `inventory_balances` (`on_hand`, `reserved`), `inventory_ledger_entries` (`on_hand_delta`, `reserved_delta`), `order_items` (`quantity`), `reservation_allocations` (`quantity`), `transfer_items` (`quantity`), and `reconciliation_discrepancies` (`observed_*`).
   - Looks up `SELECT allow_fractional FROM products WHERE organization_id = NEW.organization_id AND id = NEW.product_id FOR KEY SHARE` (or `FOR SHARE`? Wait: row-level `SELECT allow_fractional FROM products` without locking `FOR UPDATE` — use plain `SELECT` or `FOR KEY SHARE` inside trigger: plain `SELECT` in MVCC reads committed `allow_fractional`, and because `trg_prevent_used_product_uom_or_fractional_change` prevents changing `allow_fractional` once any balance/ledger/order exists, **Wait — what if transaction A flips `allow_fractional` `true -> false` on an *unused* product concurrently as transaction B inserts the first `0.5` `order_item`?!** Acquisition of `products FOR SHARE` inside `OrderService`/`InventoryService`/`TransferService` already serializes against `ProductService` (`FOR NO KEY UPDATE`), AND `trg_enforce_product_fractional_quantity` using `SELECT allow_fractional ... FOR SHARE` ensures even non-service SQL writers serialize cleanly against `ProductService` `UPDATE products`!).
   - Rejects with explicit SQLSTATE `check_violation` (`23514`) if `allow_fractional = FALSE AND val != trunc(val)`.

---

## 4. Required Migration & Integrity Integration Tests (`R1A`)

1. **Migration + Backfill Test (`FlywayMigrationAndSchemaValidationTest` + dedicated V5 test):**
   - Seed synthetic `V4` rows (`organizations`, `products`, `orders` incl. `external_order_reference`, `reservations` (`EXPIRED` + `RELEASED`), `inventory_balances`, `inventory_ledger_entries`, `order_items`, `transfer_items`, `reconciliation_discrepancies`, `idempotency_records` both completed and NULL-status), apply `V5` + `V5.1`, assert Hibernate `ddl-auto: validate` passes cleanly, assert all widened rows equal `N.0000`, `organizations.default_currency == 'USD'`, `organizations.timezone == 'Asia/Kolkata'`, and ledger-to-balance sums match cleanly.
2. **DB Constraint & Trigger Tests (`DatabaseV5SchemaIntegrityIntegrationTest`):**
   - Attempt direct SQL `INSERT` of `0.5` into `inventory_ledger_entries` / `order_items` / `products.reorder_threshold` when `allow_fractional = FALSE` → fails `23514`.
   - Insert `12.5000` cleanly when `allow_fractional = TRUE` (including updating `inventory_balances.on_hand` & `order_items`).
   - Attempt direct SQL `UPDATE products SET base_uom = 'KG'` or `allow_fractional = TRUE` after an `order_item` or `inventory_ledger_entry` exists → rejected by trigger.
   - Verify `uq_reservations_active_per_order` permits `(orderId, 'EXPIRED')` + `(orderId, 'ACTIVE')` concurrently while rejecting two `(orderId, 'ACTIVE')` rows (`23505`).
   - Verify `uq_orders_external_ref_active` permits duplicate `external_order_reference` when prior order is `'CANCELLED'`, and rejects duplicate active references (`23505`).
   - Verify `idempotency_records` check constraint accepts `(EXPIRED_TOMBSTONE, status=409, body=NULL)` and rejects `(COMPLETED, status=200, body=NULL)`.
