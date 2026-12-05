# ADR-015: Fixed-Precision Decimal Quantities, Units of Measure, Currency & Timezone

| Field | Value |
|---|---|
| **Status** | Accepted (R1A Foundation / R1B Purchasing Extensions) |
| **Date** | 2026-12-05 |
| **Authoritative Reference** | [ENGINEERING_BLUEPRINT.md §4](../ENGINEERING_BLUEPRINT.md#4-database-and-data-integrity) |

---

## Context

In `V1__create_initial_schema.sql` through `V4`, STOCKGUARD stored all stock quantities as integer `BIGINT` (`long`) without unit-of-measure metadata, while monetary columns (`orders.total_amount`, `order_items.unit_price`) already used `NUMERIC(19,4)` with `MonetaryValidator`. Additionally, `organizations` stored no default currency or operating timezone (`orders.currency` defaulted strictly to `'USD'`).

Wholesalers and distributors handle both discrete packaged goods (`UNIT`, `PCS`, `BOX`, `CARTON` — including buying `24 BOX` of `12 PCS` = `288 PCS`) and bulk continuous materials (`12.5 KG`, `1.75 L`, `3.5 M`), alongside regional currencies such as `INR` and local IANA timezones such as `Asia/Kolkata`.

---

## Decision

1. **Fixed-Precision `NUMERIC(19,4)` + Java `BigDecimal`:**
   - Migrate all stock, ledger, order, reservation, transfer, and reconciliation quantity columns (`V1`/`V4`) from `BIGINT` to PostgreSQL `NUMERIC(19,4)` (`MAX = 999,999,999,999,999.9999`, `min positive delta = 0.0001`).
   - All Java domain entities, JDBC mappers, DTOs, dashboard aggregates, and audit logs use `BigDecimal` (`compareTo`/`signum`, never scale-sensitive `.equals()`).
   - **Pre-DB Precision Validation:** Mirror `MonetaryValidator` with `NumericQuantityValidator` enforcing `stripTrailingZeros().scale() <= 4` and `integerDigits <= 15` **before** PostgreSQL JDBC binding so PostgreSQL never silently rounds excess decimals (e.g., `10.12345` is rejected `400`).
2. **Canonical Plain Decimal Strings in JSON API Contracts:**
   - v1.1 API responses serialize `BigDecimal` quantities as canonical plain decimal strings (`.stripTrailingZeros().toPlainString()`, e.g., `"12.5"`, `"288"`).
   - *Technical Rationale:* Although `NUMERIC(19,4)`'s integer part (`10^15 - 1`) fits inside `Number.MAX_SAFE_INTEGER`, combining >=12 integer digits with 4 fractional digits (`16` significant decimal digits) exceeds IEEE-754 `binary64`'s ~15.95 decimal digits and base-2 float arithmetic introduces fractional rounding drift (`0.1 + 0.2`). Request deserialization accepts both decimal strings and numbers mapped directly to `BigDecimal`.
3. **Single Canonical `base_uom` + Immutable `allow_fractional`:**
   - `products` adds `base_uom VARCHAR(20) NOT NULL DEFAULT 'UNIT'` (`UNIT`, `PCS`, `BOX`, `CARTON`, `CASE`, `PACK`, `KG`, `G`, `L`, `ML`, `M`), `allow_fractional BOOLEAN NOT NULL DEFAULT FALSE`, and `reorder_threshold NUMERIC(19,4) NOT NULL DEFAULT 0`.
   - When `allow_fractional = false`, service validation enforces `stripTrailingZeros().scale() <= 0`.
   - **Mandatory Defense-in-Depth Database Triggers (`V5` / `V6`):** Because existing `ProductService` (`L22-77`) and `DemoEnvironmentSeeder` (`L82,357`) mutate products via Spring Data JPA `ProductRepository` (including `reorder_threshold`), service-layer checks alone do not cover every writer. PostgreSQL triggers (`BEFORE UPDATE OF base_uom, allow_fractional ON products` blocking mutation once ledger/order/PO rows exist, and `BEFORE INSERT OR UPDATE` enforcing `val = trunc(val)` when `allow_fractional = false` across product/balance/ledger/line tables) enforce both invariants at the database layer alongside Java `NumericQuantityValidator` + `FOR NO KEY UPDATE` / `FOR SHARE` service locks (`409 Conflict` / `400`).
4. **Optional Flat Purchasing Pack Multiplier (No General UOM Engine):**
   - All balances, ledger entries, allocations, transfers, order quantities, and PO receipts execute exclusively in canonical `base_uom`.
   - In R1B, `products` optionally defines `purchase_uom` and `units_per_purchase_uom NUMERIC(19,4) (> 0; scale <= 0 for discrete SKUs)` as defaults overridable per PO line. Receiving `24 BOX` at `12 PCS/BOX` computes `288 PCS` in `base_uom` while freezing `uom_snapshot`, `purchase_uom_snapshot`, `pack_qty_snapshot`, and `pack_multiplier_snapshot` on PO/receipt lines.
5. **Organization Currency & Timezone:**
   - `organizations` adds `default_currency VARCHAR(3)` (existing orgs backfilled `'USD'`, new orgs default `'INR'`) and `timezone VARCHAR(64) NOT NULL DEFAULT 'Asia/Kolkata'` (validated via `ZoneId`). Orders/POs remain single-currency UTC-persisted (`TIMESTAMPTZ`) with org-timezone presentation.

---

## Consequences

- **Benefits:** Unified exact arithmetic for both discrete cartons and fractional weights/liquids/lengths; zero historical ledger corruption; zero float drift across JS/Java/Postgres.
- **Trade-offs:** Requires updating existing R1 `BIGINT`/`Long` test suites and dashboard DTOs cleanly in `R1A`; dynamic multi-level UOM conversion graphs remain out of scope.
