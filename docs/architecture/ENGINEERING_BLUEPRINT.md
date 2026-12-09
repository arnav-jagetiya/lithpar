# STOCKGUARD — Consolidated Engineering Blueprint (v1.1)

| Field | Value |
|---|---|
| **Status** | Release Candidate Specification (Ready for Phase 3 Review & Freeze Gate) |
| **Version** | `1.1.0` |
| **Date** | `2026-12-05` |
| **Canonical Baseline** | `stockguard-reconstructed-candidate` · Branch `main` · HEAD `0a3f8c4d51654b1f37deadc95b12b239e2c0653f` |
| **Execution Plans** | **R1A Plan:** [R1A_IMPLEMENTATION_PLAN.md](../plans/r1a/R1A_IMPLEMENTATION_PLAN.md) · [Backlog](../plans/r1a/R1A_TASK_BACKLOG.md) · [Migrations](../plans/r1a/R1A_MIGRATION_PLAN.md) · [Verification](../plans/r1a/R1A_VERIFICATION_MATRIX.md) |
| **Supersedes / Consolidates** | [System Architecture](system-architecture.md) (M1–M6 preliminary drafts), [Requirements & Scope](../project-bible/02-requirements-and-scope.md), [Transaction Design](../database/transaction-design.md), and v1.0–v1.1 Discovery Audits |
| **Authoritative ADRs** | [ADR-001](adr/ADR-001-modular-monolith.md)–[ADR-014](adr/ADR-014-observability-prometheus-metrics-and-security.md) *(with v1.1 Amendments on ADR-003, ADR-005, ADR-007)*; [ADR-015](adr/ADR-015-decimal-quantities-uom-currency-timezone.md), [ADR-016](adr/ADR-016-invitations-and-transactional-email-outbox.md), [ADR-017](adr/ADR-017-procurement-receiving-and-receipt-corrections.md) |

> [!IMPORTANT]
> **Implementation Boundary:** Sections describing the **Existing Verified Baseline (`V1`–`V4` at HEAD `0a3f8c4d...`)** preserve that historical baseline; statements that no `V5+` work is implemented are historical, not current status. Current source includes implemented R1A work, including `R1A-M1-01` and the `V5`/`V5_1` decimal quantity migrations. For item-by-item current and deferred R1A/R1B/R2/R3 status, use the [R1A backlog](../plans/r1a/R1A_TASK_BACKLOG.md); for milestone gates and acceptance-test evidence requirements, use the [R1A verification matrix](../plans/r1a/R1A_VERIFICATION_MATRIX.md).

---

## 1. Product Definition

### 1.1 Problem Statement & Target Customer Hypothesis
- **[Market Hypothesis — External Research & Discovery]** Growing wholesalers, industrial distributors, and product-based SMEs (initially modeled for Indian B2B supply chains in `INR` / `Asia/Kolkata`, built on globally extensible ISO-4217 / IANA primitives) outgrow spreadsheets before they are ready for heavy full-suite ERPs. Their sharpest operational failures occur at warehouse boundaries: concurrent overselling across channels, stale spreadsheets during inbound deliveries, unrecorded inter-warehouse stock movements, stranded reservations, and unexplainable balance drift between paperwork and floor stock.
- **Core Product Thesis:** Provide a focused, transactionally strict **multi-warehouse inventory operations platform and inventory system of record** grounded in ACID ledger conservation rather than attempting to become an all-in-one accounting, payroll, or manufacturing ERP.

### 1.2 Product Positioning & Differentiation
- **Modular Monolith Source of Truth:** Unlike spreadsheet trackers or eventually consistent plugins, PostgreSQL 16 acts as the sole authoritative inventory ledger (`inventory_balances` + append-only `inventory_ledger_entries`), enforcing conservation laws (`available = on_hand - reserved >= 0`) under pessimistic row locking.
- **Portfolio & Engineering Showcase Standard:** Built to demonstrate production-grade transactional correctness, deterministic multi-warehouse allocation, clean React/TypeScript operational UX, and verifiable Testcontainers concurrency testing.

### 1.3 Product Principles & Non-Goals
- **Principles:** Conservation over convenience; explicit state transitions over hidden magic; deterministic locking over blind optimistic retries; pure read-validate-before-write outcomes over silent partial commits; append-only accountability (`inventory_ledger_entries`, `audit_logs`, `goods_receipts`, `goods_receipt_corrections`, `purchase_order_amendments`).
- **Explicit Non-Goals (R1):** Full double-entry GL/tax invoicing, GST/e-waybill statutory filing, payroll/HR, complex shop-floor manufacturing BOMs, multi-currency FX gain/loss accounting, distributed microservices/Kafka, mobile native apps, and multi-warehouse bin-level optimization (bins deferred to R2).

### 1.4 User Roles & Primary Operational Workflows

| Role | Primary Persona | Core Operational Workflows |
|---|---|---|
| **`ADMIN`** | Founder / Operations Director | Organization settings (`default_currency`, `timezone`), member provisioning & role assignment, invitations/resends/revokes, product/warehouse/supplier lifecycle, all operational & correction commands, audit & reconciliation oversight. |
| **`MANAGER`** | Warehouse & Inventory Manager | Catalog (`products`, `warehouses`, `suppliers`), purchase orders (create, submit, amend, short-close, cancel), receipt corrections (`procurement:correct_receipt`), reconciliation trigger & discrepancy triage, stock adjustments, audit log inspection. |
| **`OPERATOR`** | Floor / Dock / Sales Desk Staff | Daily stock receiving (`inventory:receive` & `procurement:receive`), stock adjustments (`inventory:adjust`), inter-warehouse transfers, sales order lifecycle (create, reserve, release pending holds, confirm, fulfill, cancel). |
| **`VIEWER`** | Read-Only Observer | Read-only visibility across dashboards, balances, transactions, orders, reservations, transfers, POs, receipts, discrepancies, and team directory *(excludes `audit:view` per canonical [role-permission-matrix.md](../security/role-permission-matrix.md#L56-L88))*. |

*(Verified Code-vs-Doc Drift Targeted for R1A Remediation: `docs/security/role-permission-matrix.md:56,88` and `AuditLogController.java:24` Javadoc explicitly restrict `audit:view` to `ADMIN` and `MANAGER` only, whereas `RolePermissions.java:82`, `RolePermissionsTest.java:34`, `AuditLogApiIntegrationTest.java:214`, and `AuthProvider.tsx:249,290` currently grant `audit:view` to `VIEWER`. Per product policy, R1A aligns `RolePermissions.java`, `AuthProvider.tsx`, and those tests to exclude `VIEWER` from `audit:view`.)*

---

## 2. Product Scope and Release Roadmap

Strict phasing prevents scope creep while building prerequisite invariants bottom-up:

| Release | Theme & Strict Scope Boundary | Hard Prerequisites |
|---|---|---|
| **R1A — Integrity & Core Operational Correctness** | • `InventoryService` refactor to outer `REQUIRES_NEW` retry loop + pure JDBC `Warehouse → Product → Balance` locks inside idempotency boundary<br>• Typed `OperationOutcome<T>` replacing unchecked domain-rejection exceptions across transactional proxies (`ADR-007` amended)<br>• `NUMERIC(19,4)` / `BigDecimal` quantity migration (`V5`), canonical decimal-string API responses, DB triggers + service guards for immutable `base_uom`/`allow_fractional` & integer discrete enforcement, `reorder_threshold`, Org `default_currency` & `timezone` (`ADR-015`)<br>• Partial unique index `uq_reservations_active_per_order` + manual `POST /api/reservations/{id}/release` (`ADR-005` amended)<br>• Retire unreachable `FULFILLING` from active R1 API/UI; add `EXPIRED` count to `DashboardService`<br>• Mandatory `Idempotency-Key` enforcement, canonical typed SHA-256 digest, **7-day full replay / 365-day compact tombstone retention** + batch purge worker<br>• Race-safe Product/Warehouse deactivation + reactivation + audit logging<br>• Harden `ReservationExpirationWorker` (`@Profile("!test")` + `ContextClosedEvent`)<br>• Enforce `ADMIN`/`MANAGER`-only `audit:view` (aligning `RolePermissions.java:82` + tests + `AuthProvider.tsx` to `role-permission-matrix.md`), remove phantom `'organization:manage'` in `AuthProvider.tsx:250`, enforce backend `/auth/me` authority hydration, wire frontend `Idempotency-Key` generation, sync OpenAPI | Canonical baseline `0a3f8c4d...` |
| **R1B — Invitations, Procurement & Supply Visibility** | • `users.full_name` addition + team directory email/name hydration<br>• Email invitations + lease-based transactional `email_outbox` (`SKIP LOCKED`, Mailpit dev / SMTP prod, `ADR-016`)<br>• `suppliers` CRUD + deactivation guards<br>• `purchase_orders` (`DRAFT → SUBMITTED → PARTIALLY_RECEIVED → RECEIVED / CLOSED_SHORT / CANCELLED`) + authorized `RECEIVED` reopening via immutable `purchase_order_amendments`<br>• `goods_receipts` (`accepted`/`damaged`/`rejected`, cumulative cap `<= ordered`, non-exceptional cross-PO `supplier_reference` uniqueness, `ADR-017`)<br>• Immutable `goods_receipt_corrections` (Case 1 available reversal + Case 2 blocked-stock investigation audit via same-TX `AuditLogService`)<br>• Incoming stock projection read model + low-stock alerts (`available <= reorder_threshold`) | Complete R1A (`V5`, `OperationOutcome`, `NUMERIC(19,4)`, idempotency, lock closure) |
| **R2 — Operational Completeness** | • Whole-file validated, dry-run previewed, all-or-nothing idempotent CSV imports (products, opening balances) & org-timezone CSV exports<br>• Partial order fulfillment / backorders & warehouse picking/packing<br>• Physical cycle counting & customer/supplier RMA returns (Case 3 RTV)<br>• Storage bins/zones & barcode/QR scan workflows<br>• Inventory valuation reporting (`REPORTS_VIEW`) **strictly gated on an approved R2 costing ADR (`FIFO` vs `AVCO`)** | R1B `unit_cost` receipts + R1A ledger |
| **R3 — Integrations & Extended Capabilities** | • Machine API client credentials (`api_clients`)<br>• General outbound transactional webhook dispatcher<br>• Accounting & e-commerce channel sync + lot/batch/serial tracking<br>• Optional two-step `FULFILLING` pick/pack state if operationally justified<br>• Redis/distributed rate limiting if multi-instance horizontal scaling is adopted | R2 operational workflows |

---

## 3. Domain Architecture

### 3.1 Bounded Contexts & Entity Ownership

```mermaid
erDiagram
    Organization ||--o{ OrganizationMembership : "scopes"
    Organization ||--o{ OrganizationInvitation : "issues"
    Organization ||--o{ Product : "owns"
    Organization ||--o{ Warehouse : "operates"
    Organization ||--o{ Supplier : "procures from"
    Organization ||--o{ InventoryBalance : "stores"
    Organization ||--o{ Order : "fulfills"
    Organization ||--o{ PurchaseOrder : "orders"
    Organization ||--o{ Transfer : "relocates"
    Organization ||--o{ IdempotencyRecord : "deduplicates"
    Organization ||--o{ AuditLog : "audits"

    User ||--o{ OrganizationMembership : "joins"
    User ||--o{ AuthSession : "authenticates"
    AuthSession ||--o{ RefreshToken : "rotates"
    OrganizationInvitation ||--o{ EmailOutbox : "enqueues"

    Warehouse ||--o{ InventoryBalance : "balances"
    Product ||--o{ InventoryBalance : "balances"
    InventoryTransaction ||--o{ InventoryLedgerEntry : "groups"

    Order ||--o{ OrderItem : "contains"
    Order ||--o{ Reservation : "holds (<=1 ACTIVE)"
    Reservation ||--o{ ReservationAllocation : "allocates"

    Supplier ||--o{ PurchaseOrder : "supplies"
    PurchaseOrder ||--o{ PurchaseOrderItem : "lines"
    PurchaseOrder ||--o{ PurchaseOrderAmendment : "amends"
    PurchaseOrder ||--o{ GoodsReceipt : "receives"
    GoodsReceipt ||--o{ GoodsReceiptItem : "line splits"
    GoodsReceipt ||--o{ GoodsReceiptCorrection : "corrects"
    GoodsReceiptCorrection ||--o{ GoodsReceiptCorrectionItem : "reverses"
```

### 3.2 Domain Entity Summary (`Existing` vs `R1A`/`R1B Additions`)
- **Existing (`V1`–`V4` Verified):** `Organization`, `User`, `OrganizationMembership`, `AuthSession`, `RefreshToken`, `Product`, `Warehouse`, `InventoryBalance`, `InventoryTransaction`, `InventoryLedgerEntry`, `Order`, `OrderItem`, `Reservation`, `ReservationAllocation`, `Transfer`, `TransferItem`, `IdempotencyRecord`, `AuditLog`, `ReconciliationDiscrepancy`.
- **R1A Schema Extensions (`V5`):** `organizations` (`default_currency`, `timezone`); `products` (`base_uom`, `allow_fractional`, `reorder_threshold`); `order_items` (`uom_snapshot`); `orders` (`uq_orders_external_ref_active`); `reservations` (`uq_reservations_active_per_order`); `idempotency_records` (`state`, `resource_id`, `tombstone_expires_at`); `NUMERIC(19,4)` widening across all quantity columns.
- **R1B Schema Additions (`V6`):** `users` (`full_name`); `organization_invitations` & `email_outbox`; `products` (`purchase_uom`, `units_per_purchase_uom`); `suppliers`, `purchase_orders`, `purchase_order_items`, `purchase_order_amendments`, `goods_receipts`, `goods_receipt_items`, `goods_receipt_corrections`, `goods_receipt_correction_items`.

### 3.3 Authoritative State Machines

```mermaid
stateDiagram-v2
    direction LR
    [*] --> PENDING: Create Order
    PENDING --> CONFIRMED: confirm (requires ACTIVE resv)
    PENDING --> EXPIRED: Expiration Worker (TTL elapsed)
    PENDING --> CANCELLED: cancel (releases resv if ACTIVE)
    CONFIRMED --> FULFILLED: fulfill (consumes resv, -on_hand -reserved)
    CONFIRMED --> CANCELLED: cancel (releases resv)
```

- **Reservation States (`reservations.status`):** `∅ → ACTIVE → {CONSUMED | RELEASED | EXPIRED}`. At most **one `ACTIVE`** row per `(organization_id, order_id)`; manual `RELEASED` keeps `order = PENDING` enabling re-reservation (`uq_reservations_active_per_order`).
- **Purchase Order States (`purchase_orders.status`, R1B):** `∅ → DRAFT → SUBMITTED → {PARTIALLY_RECEIVED | RECEIVED | CANCELLED}`; `DRAFT → CANCELLED`; `PARTIALLY_RECEIVED → {PARTIALLY_RECEIVED | RECEIVED | CLOSED_SHORT}`; `RECEIVED → {PARTIALLY_RECEIVED | SUBMITTED}` via authorized `amend` or `postReceiptCorrection`. `CLOSED_SHORT` and `CANCELLED` are strictly terminal.
- **Discrepancy States (`V4`):** `OPEN | ACKNOWLEDGED | INVESTIGATING → RESOLVED | REJECTED`.
- **Invitation States (`R1B`):** `PENDING → ACCEPTED | REVOKED | EXPIRED` (strictly independent of `email_outbox`: `PENDING → PROCESSING → SENT | FAILED_RETRY | DEAD_LETTER | SUPERSEDED`).

---

## 4. Database and Data Integrity

### 4.1 Multi-Tenant Relational Integrity & Append-Only Triggers
- All tenant tables carry `organization_id UUID NOT NULL`, composite `(organization_id, id)` unique targets, and composite `ON DELETE RESTRICT` foreign keys (`V1`, `V4`).
- Dual PostgreSQL role bootstrap (`backend/init-db/01-init-roles.sh`): `OWNER_DB_USER` runs Flyway DDL migrations; `APP_DB_USER` executes runtime DML only.
- `V2__enforce_append_only_ledgers.sql` statement triggers (`prevent_immutable_table_mutation()`) protect `inventory_ledger_entries` and `audit_logs`; R1B `V6` extends this exact trigger to `purchase_order_amendments`, `goods_receipts`, `goods_receipt_items`, `goods_receipt_corrections`, and `goods_receipt_correction_items`, and extends `V1`'s `chk_inventory_transactions_type` (`+'RECEIPT_CORRECTION'`) and `chk_inventory_transactions_reference_pair` (`+'PURCHASE_ORDER', 'GOODS_RECEIPT', 'GOODS_RECEIPT_CORRECTION'`). *(Security note: triggers enforce runtime immutability against `APP_DB_USER`, not cryptographic hash chaining against superusers/DB owners.)*

### 4.2 Complete `NUMERIC(19,4)` / `BigDecimal` Migration & Precision Contract (`ADR-015`)
1. **Database Type (`V5`):** `ALTER TABLE ... ALTER COLUMN ... TYPE NUMERIC(19,4)` on `inventory_balances` (`on_hand`, `reserved`), `inventory_ledger_entries` (`on_hand_delta`, `reserved_delta`), `order_items` (`quantity`), `reservation_allocations` (`quantity`), `transfer_items` (`quantity`), and `reconciliation_discrepancies` (`observed_*`). Same `NUMERIC(19,4)` applies to `products.{reorder_threshold, units_per_purchase_uom}` and all R1B PO/Receipt/Correction quantity columns.
2. **Java Type Migration Scope:** Update all entities, DTOs, `DashboardSummaryResponse`, `WarehouseDashboardResponse`, `JdbcDashboardOperations`, `JdbcInventoryOperations`, `JdbcReservationOperations`, `JdbcOrderOperations`, `JdbcDiscrepancyOperations`, `AuditLogService` delta/qty signatures, and `DemoEnvironmentSeeder` from `long`/`Long` to `BigDecimal`.
3. **Validation, No-Silent-Rounding & Database Defense-in-Depth:**
   - **DTO / Service Layer:** `NumericQuantityValidator` enforces `integerDigits <= 15`, `stripTrailingZeros().scale() <= 4` (`MAX = 999999999999999.9999`) **before** PostgreSQL JDBC bind; discrete products (`allow_fractional = false`) enforce `stripTrailingZeros().scale() <= 0`.
   - **Database-Level Trigger Enforcement (`V5` / `V6`, Closing JPA/Direct-SQL Gaps):** Because existing `ProductService` (`L22-77`) and `DemoEnvironmentSeeder` (`L82,357`) write via Spring Data JPA `ProductRepository` (including `reorder_threshold`) rather than JDBC services, service-only checks cannot cover every writer. PostgreSQL triggers are **mandatory**:
     1. `trg_prevent_used_product_uom_change` (`BEFORE UPDATE OF base_uom, allow_fractional ON products`) raises `restrict_violation` if any row references `NEW.id` in `inventory_ledger_entries`, `order_items`, or (`V6`) `purchase_order_items` (matching `ProductService` `FOR NO KEY UPDATE` `409 Conflict` check).
     2. `trg_enforce_product_fractional_quantity` (`BEFORE INSERT OR UPDATE` on `products.reorder_threshold`, `products.units_per_purchase_uom`, `inventory_balances`, `inventory_ledger_entries`, `order_items`, `reservation_allocations`, `transfer_items`, `reconciliation_discrepancies`, and R1B procurement/receipt line tables) verifies `(val = trunc(val))` whenever `allow_fractional = FALSE`.
4. **JSON Wire Representation:** Serialize quantities in API responses as canonical plain decimal strings (`.stripTrailingZeros().toPlainString()`, avoiding IEEE-754 `binary64` 16-digit truncation & float drift) while accepting strings or numbers directly into `BigDecimal` on input.
5. **Pack Conversion Boundary:** Ledger & balances store strictly `base_uom`. Optional flat pack conversion (`24 BOX × 12 PCS = 288 PCS`) computes exact `base_quantity = pack_qty × multiplier`, validated against `allow_fractional`, and freezes snapshots (`uom_snapshot`, `purchase_uom_snapshot`, `pack_qty_snapshot`, `pack_multiplier_snapshot`) on PO & receipt items.

### 4.3 Supplier Reference Uniqueness Scope & Non-Exceptional Conflict SQL (`R1B V6`)
- **Approved Scope:** `(organization_id, supplier_id, normalized_supplier_reference)` when non-blank. (`goods_receipts` embeds `supplier_id` constrained via composite FK `(organization_id, purchase_order_id, supplier_id) REFERENCES purchase_orders(organization_id, id, supplier_id)` and drops any forward FK to `inventory_transactions`.)
- **Schema Enforcement:**
  ```sql
  CONSTRAINT chk_goods_receipts_supplier_ref_norm CHECK (
      (supplier_reference IS NULL AND normalized_supplier_reference IS NULL)
      OR (
          normalized_supplier_reference = upper(trim(supplier_reference))
          AND length(normalized_supplier_reference) > 0
      )
  )
  CREATE UNIQUE INDEX uq_goods_receipts_org_supplier_ref
      ON goods_receipts (organization_id, supplier_id, normalized_supplier_reference)
      WHERE normalized_supplier_reference IS NOT NULL;
  ```
- **Conflict-Free Claim SQL (Executed Before Balance/Child/PO-Item Writes):**
  ```sql
  INSERT INTO goods_receipts (...) VALUES (...)
  ON CONFLICT (organization_id, supplier_id, normalized_supplier_reference)
  WHERE normalized_supplier_reference IS NOT NULL
  DO NOTHING RETURNING id;
  ```
- **Recommended R1B Namespace Default (`DEC-01`):** In R1B, the supplier **delivery challan / packing-slip reference** serves as the primary dock receipt `supplier_reference` sharing a single normalized namespace per `(organization_id, supplier_id)`; vendor invoice reconciliation can be introduced cleanly in R2 if required (`DEC-01` records the unresolved business assumption).

---

## 5. Transaction and Concurrency Architecture

### 5.1 Core Transaction Model (`JpaTransactionManager` + `OperationOutcome<T>`)
- **[Verified]** Spring Boot 4.1.2 auto-configures a single `JpaTransactionManager` binding Hibernate `EntityManager` (`open-in-view: false`) and `JdbcTemplate` to the same physical PostgreSQL `READ COMMITTED` connection.
- **No Savepoints:** Savepoints under `JpaTransactionManager` fail when inner `@Transactional(REQUIRED)` proxies mark `globalRollbackOnly = true` or when dirty Hibernate Session state survives JDBC rollback. Therefore:
  1. **Non-Transactional Orchestrator (`Service`):** Loops `attempt = 1..3` with exponential backoff + jitter on PostgreSQL transient lock failures (`40P01`, `40001`, lock timeouts).
  2. **Single `TransactionTemplate(PROPAGATION_REQUIRES_NEW)` Per Attempt:** Wraps Step 1 (Idempotency claim via `Propagation.REQUIRED`) → Step 2 (Pure JDBC `FOR SHARE`/`FOR UPDATE` validation — zero SQL writes, zero JPA entity mutations) → Step 3 (`OperationOutcome.Success` atomic writes OR `OperationOutcome.DeterministicRejection` committing `idempotency_records` `4xx` cleanly with `rollbackOnly == false`).
  3. **Exception Handling:** Any `DataAccessException` or unexpected runtime exception escapes un-caught, rolling back the entire attempt (`idempotency_records` + writes) before orchestrator retries or propagates `5xx`.

```mermaid
flowchart TD
    O["Orchestrator (No @Transactional, up to 3 attempts)"] --> TX["TransactionTemplate(REQUIRES_NEW)"]
    TX --> S1["1. IdempotencyService claim/lookup (REQUIRED)"]
    S1 -->|COMPLETED + hash match| R["Replay cached status & body -> COMMIT"]
    S1 -->|COMPLETED/TOMBSTONE + hash diff| C["409 Key Conflict (no mutate)"]
    S1 -->|TOMBSTONE expired| G["410 Expired + resourceId -> COMMIT"]
    S1 -->|First owner IN_PROGRESS| S2["2. Pure JDBC Locks & Validation (0 writes, 0 JPA saves)"]
    S2 -->|Valid| S3A["3A. Writes + Audit(REQUIRED) + idempotency=COMPLETED(200/201) -> COMMIT"]
    S2 -->|Business Reject / ON CONFLICT DO NOTHING empty| S3B["3B. Optional qualifying Audit(REQUIRED) + idempotency=COMPLETED(4xx) -> COMMIT"]
    S2 & S3A & S3B -.->|40P01 / 40001 / Infra Error| RB["Full Attempt ROLLBACK -> Fresh REQUIRES_NEW Retry"]
```

### 5.2 Deterministic Six-Tier Lock Hierarchy & Workflow Matrix (`ADR-003` Amended)
Locks strictly descend tiers (`Tier 1 Idempotency → Tier 2 Order/Resv → Tier 3 PO/Items/Receipt → Tier 4 Supplier/Warehouse/Product → Tier 5 InventoryBalances → Tier 6 Child Inserts/FK FOR KEY SHARE`) with ascending UUID sort keys inside every multi-row tier (`warehouse_id ASC`, `product_id ASC`, `po_item_id ASC`, `(product_id ASC, warehouse_id ASC)`):

- **Closing `FOR KEY SHARE` vs `FOR NO KEY UPDATE` Deactivation Races:** Every dependency creator (`InventoryService` refactored out of pre-TX JPA checks, `TransferService`, `OrderService.createOrder`, `ReservationService`, `PurchaseOrderService.create/submit/amend`, `GoodsReceiptService`) **must** acquire `FOR SHARE` on referenced `Supplier → Warehouse(s) id ASC → Product(s) id ASC` *before* checking `active == true` or inserting child FK rows.
- **Deactivation Locking (`Product`, `Warehouse`, `Supplier`):** Acquires target master **`FOR NO KEY UPDATE` first** under `READ COMMITTED`, locks existing balances (`FOR SHARE` ordered `product_id ASC, warehouse_id ASC`), then executes **lock-free plain MVCC `SELECT EXISTS`** checks against open orders/POs (`PENDING` unreserved orders for Product; `DRAFT`/`SUBMITTED`/`PARTIALLY_RECEIVED` POs for Product/Warehouse/Supplier). Because plain MVCC reads hold no Tier 2/3 locks, `PO → Master` cannot form a circular wait with `Master → Balance`.
- **Cross-PO Receipt Lock Safety:** `postGoodsReceipt` executes `tryInsertGoodsReceipt` (`ON CONFLICT DO NOTHING`) **before** `ensureBalanceRowExists` and `inventory_balances FOR UPDATE`, preventing any wait-graph cycle between `uq_goods_receipts_org_supplier_ref` and `inventory_balances`.
- **Deactivation Recovery UX:** Blocked `409 Conflict` payloads return blocking order IDs, PO numbers, and stock counts alongside direct UI navigation links and reactivation (`POST /api/{products,warehouses,suppliers}/{id}/activate`) so documents are never permanently stranded.

---

## 6. Idempotency and API Contracts

### 6.1 Endpoint Classification
- **Mandatory `Idempotency-Key` (`400 IDEMPOTENCY_KEY_REQUIRED` if missing/blank; length 16..128):**
  - `POST /api/inventory/{opening-balances,receipts,adjustments}`, `POST /api/transfers`
  - `POST /api/orders`, `POST /api/orders/{id}/{confirm,cancel,fulfill}`
  - `POST /api/reservations`, `POST /api/orders/{id}/reserve`, `POST /api/reservations/{id}/release` (`+ /api/orders/{orderId}/release`)
  - `POST /api/inventory/reconciliation/trigger` *(prevents double-incrementing `consecutive_detection_count` verified at `DiscrepancyController.java:44-51`)*
  - **R1B:** `POST /api/invitations`, `POST /api/invitations/{id}/{resend,revoke}`, `POST /api/purchase-orders`, `POST /api/purchase-orders/{id}/{submit,amend,cancel,short-close}`, `POST /api/purchase-orders/{id}/receipts`, `POST /api/goods-receipts/{receiptId}/corrections`
- **Optional `Idempotency-Key` (Unique SKU/Code guarded on retry without key):** `POST /api/{products,warehouses,suppliers}`
- **Excluded (PUT / State Toggles / Auth / Single-Use Token):** `PUT /api/{products,warehouses,suppliers}/{id}`, `PATCH /api/organizations/current/settings`, `POST /api/{products,warehouses,suppliers}/{id}/{activate,deactivate}`, `PATCH /api/inventory/reconciliation/discrepancies/{id}` (optimistic `version`), `POST /api/invitations/accept` (single-use token), `/api/auth/*`, `GET /*`.

### 6.2 Canonical Digest, Retention & Finite-Window Honesty
- **Digest Scope:** `SHA-256` of typed validated envelope `{ orgId, principalId, scope, pathParams, body }` with object keys sorted lexicographically, `null` object properties omitted, array element order preserved, timestamps UTC ISO-8601 `Z`, and `BigDecimal` scalars normalized via `stripTrailingZeros()` (`-0.0 → "0"`, `.toPlainString()`).
- **Two-Phase Retention (`V5` adds `state`, `resource_id`, `tombstone_expires_at`):**
  - **Approved Standard Operational Policy (All R1A Inventory/Transfer/Order/Reservation/Reconciliation & R1B Procurement/Receiving POSTs):** `7 days` (`168h`) full response replay (`COMPLETED` cached body) followed by `365 days` compact tombstone retention (`EXPIRED_TOMBSTONE` clears `response_body = NULL`, preserving hash + status + `resource_id`, returning **`410 Gone` (`IDEMPOTENCY_RECORD_EXPIRED`)** with `{ resourceType, resourceId }` for client `GET` recovery).
  - **R1B PII-Minimized Exception (`POST /api/invitations*` only):** Specifically scopes `24 hours` full response replay + `30 days` compact tombstone retention solely to avoid storing invitee personal email payloads in JSONB for a year; does **not** alter the `7d / 365d` standard operational guarantee.
  - **Finite Retention Disclosure:** After tombstone deletion (`> 365d`), duplicate prevention relies strictly on state-machine guards (`PENDING → CONFIRMED`, etc.) and durable unique indexes (`uq_goods_receipts_org_supplier_ref`, `uq_orders_external_ref_active` allowing cancelled ref reuse). Unreferenced partial receipts retried after `> 365d` remain an explicitly accepted bounded residual risk.

---

## 7. Procurement and Receiving Rules (`R1B`)

1. **Permissions (`5` New Authorities in `Permission.java` → `29` Total):**
   - `procurement:view` (`ADMIN`, `MANAGER`, `OPERATOR`, `VIEWER`)
   - `procurement:create` (`ADMIN`, `MANAGER` — suppliers & draft POs)
   - `procurement:submit` (`ADMIN`, `MANAGER` — submit, amend `DRAFT/SUBMITTED/PARTIALLY_RECEIVED/RECEIVED`, cancel, short-close POs)
   - `procurement:receive` (`ADMIN`, `MANAGER`, `OPERATOR` — dock receipts)
   - **`procurement:correct_receipt`** (`ADMIN`, `MANAGER` — compensating receipt corrections)
2. **Cumulative Cap & Receipt Accounting:**
   - `goods_receipt_items` records `accepted_quantity`, `damaged_quantity`, `rejected_quantity` (`sum > 0`). Only `accepted_quantity` enters `on_hand` and writes `+RECEIPT` ledger entries; `damaged`/`rejected` remain non-stock dock records.
   - `purchase_order_items` enforces DB `CHECK (accepted_quantity + damaged_quantity + rejected_quantity <= ordered_quantity)` (`422 OVER_RECEIVE_NOT_PERMITTED` citing remaining receivable).
   - **`RECEIVED`** denotes 100% quantity-accounted (`accepted + damaged + rejected == ordered` on all lines), explicitly communicated as `Ordered / Accepted / Damaged+Rejected / Remaining` in UI.
   - Re-ordering replacements for damaged goods requires a Manager (`procurement:submit`) **PO Amendment** increasing `ordered_quantity` (or creating a new PO). Amendments record immutable `purchase_order_amendments` + audit logs, allow reopening `RECEIVED → PARTIALLY_RECEIVED / SUBMITTED`, preserve immutable `first_completed_at`, and clear active `completed_at` until recompleted.
3. **Correction Outcomes & Parity:**
   - **Case 1 (`available >= accepted_correction`):** Immutable `goods_receipt_corrections` decrements `on_hand` (`RECEIPT_CORRECTION`), decrements `purchase_order_items` counters, recomputes `PO.status` across all lines, and logs `GOODS_RECEIPT_CORRECTED`. Blocked if PO is `CLOSED_SHORT` or `CANCELLED`.
   - **Case 2 (`available < accepted_correction`):** Never fabricates synthetic `ADJUSTMENT` stock. Rejects `409 CORRECTION_BLOCKED_BY_COMMITTED_STOCK`, logs **`RECEIPT_CORRECTION_BLOCKED`** atomically inside the cached idempotent outcome via `AuditLogService (REQUIRED)`, and surfaces blocking order IDs / operational steps.
   - **Case 3 (Physical Variance / Supplier Return):** Independent floor recounts use `inventory:adjust`; commercial RTV/RMA waits for **R2**.
   - **Mathematical Parity:** Across all PO lines, `po_item.{accepted,damaged,rejected}_quantity == SUM(receipt_items) - SUM(correction_items)`, and ledger entries tied to receipts/corrections sum cleanly to `SUM(po_item.accepted_quantity)`.

---

## 8. Security and Authorization

| Control Domain | Verified Existing Baseline (`V1`–`V4`) | Planned v1.1 Enhancements (`R1A` / `R1B`) |
|---|---|---|
| **Authentication & Sessions** | BCrypt (cost 12), HS256 JWT (`15m`), opaque SHA-256 hashed single-use `refresh_tokens` in `auth_sessions` with `uq_refresh_tokens_one_active_per_session` + lineage triggers (`V3`). | Persist `users.full_name` on `/register` & `/invitations/accept` (`R1B`; currently discarded in `AuthenticationService.java:205-228`). |
| **Tenant & Request Filtering** | `SecurityConfig` (`rateLimitingFilter → csrfFilter → jwtFilter → orgContextFilter → demoGuardFilter`); mandatory `X-Organization-Id` verified against active `organization_memberships`. | Enforce non-null principal permissions directly from `/api/auth/me` (eliminate stale fallback role map & phantom `'organization:manage'` at `AuthProvider.tsx:250`). |
| **RBAC Enforcement** | **24** permissions in `Permission.java` enforced via `@PreAuthorize`; verified code drift where `RolePermissions.java:82` + `RolePermissionsTest.java:34` + `AuditLogApiIntegrationTest.java:214` + `AuthProvider.tsx:290` allow `VIEWER` `audit:view` despite `role-permission-matrix.md:56,88` and `AuditLogController.java:24`. | **[Approved R1A]** Activate `reservation:release` endpoint; restrict `audit:view` strictly to `ADMIN` & `MANAGER` (updating `RolePermissions.java`, `AuthProvider.tsx`, and the two contradicting tests); **[Approved R1B]** add **5** `procurement:*` permissions (`29` total); keep frontend guards UI-only. |
| **Audit & Immutability** | Statement triggers block app DML on `audit_logs` & `inventory_ledger_entries` (`V2`). *(Honest limit: DB-trigger append-only, not cryptographic hash-chained against DBA/owner.)* | Add audit coverage for `Product`, `Warehouse`, `OrgSettings`, `Invitations`, `Suppliers`, `PO` lifecycle & amendments, `GoodsReceipts`, `GoodsReceiptCorrections` (`GOODS_RECEIPT_CORRECTED` vs `RECEIPT_CORRECTION_BLOCKED`); make initial admin audit transactional in `AuthenticationService.register`. |
| **Rate Limiting & Invites** | In-memory `ConcurrentHashMap` in `RateLimitingFilter` (single-JVM bound). | Hash 256-bit invitation tokens (SHA-256), bind `accept` strictly to matching `normalized_email` under `FOR UPDATE`, single-use 7d expiry, revocable, `generation`-versioned (`R1B`). Distributed Redis limiter deferred to `R3`. |

---

## 9. Invitations and Outbox (`R1B`, `ADR-016`)

1. **Atomic Enqueue:** `createInvitation` / `resendInvitation` mutates `organization_invitations` (incrementing `generation`, rotating `token_hash`, marking older unsent outbox rows `SUPERSEDED`) and inserts `email_outbox (status = 'PENDING', invitation_generation)` in one DB transaction.
2. **Short-TX Lease Worker (`EmailOutboxWorker`, `@Profile("!test")`, `ContextClosedEvent` safe):**
   - **Tx 1 (Claim):** Claims batch via `FOR UPDATE SKIP LOCKED`, sets `status = 'PROCESSING'`, `claim_token = UUID`, `locked_until = NOW() + 120s`, commits immediately (recovering crashed claims past `locked_until`).
   - **External Send (Zero DB Locks Held):** Verifies current generation/status, sends via `EmailSender` port (`LoggingEmailSender` / **Mailpit** in dev compose; provider-independent `SmtpEmailSender` / HTTP adapter in prod; `10s` timeout).
   - **Tx 2 (Fenced Ack):** Updates strictly `WHERE id = ? AND status = 'PROCESSING' AND claim_token = ?`.
3. **Retry & Honest Delivery Boundaries:**
   - **Retryable (5 attempts, backoff `1m, 5m, 15m, 60m` + jitter):** Timeouts, network errors, SMTP `4xx` (`421`, `450`, `451`, `452`) & `4.x.x` enhanced codes, HTTP `429`/`5xx` REST responses.
   - **Permanent (`DEAD_LETTER`):** SMTP `5xx` (`550 5.1.1`, `551`–`554` with `5.x.x` codes) unless configured provider transient override.
   - **Stale-Email Narrow Race:** Delivery is **at-least-once**. A concurrent Resend/Revoke during SMTP handoff cannot recall an already-accepted email (`250 OK`); server verification immediately rejects stale tokens (`404`/`410`). Invitation status remains completely decoupled from `email_outbox.status`.

---

## 10. Frontend Architecture and UX

- **Stack & Design Language:** React 19 + TypeScript + Vite 7 + Tailwind v4 preserving Mineral & Signal light (`Warm Mineral`: `#F4F5EF` / `#456B1F`) and dark (`Midnight Mineral`: `#0B100F` / `#C6F36B`) palettes in `index.css`, tabular monospace figures (`tabular-nums`), hairline cards ("Spreadsheet-in-a-Frame"), GPU-only motion (`transform`/`opacity`, `prefers-reduced-motion: reduce`), and lazy-loaded `Three.js` scene (`WarehouseVisualizer.tsx` isolated to marketing route).
- **Operational Ergonomics Beyond Generic CRUD:**
  - **API Client (`src/api/client.ts`):** Wire `crypto.randomUUID()` `Idempotency-Key` across all action helpers (`orders.ts`, `transfers.ts`, `inventory.ts`, `reservations.ts`, future `procurement.ts`), retained across client retry attempts for the same action and regenerated on form change.
  - **Domain Formatting:** Render decimal string quantities directly with `base_uom` tags (`"12.5 KG"`, `"288 PCS"`), format money with document `currency` (`Intl.NumberFormat`), and render timestamps in `organization.timezone`.
  - **Workstation Views (`AppShell`):** Navigation grouped into **Operations** (`Dashboard`, `Orders`, `Reservations`, `Transfers`), **Catalog & Supply** (`Inventory`, `Warehouses`, `Products`, `Suppliers`, `Purchase Orders` [R1B]), and **Governance** (`Reconciliation`, `Team`, `Audit Logs`, `Org Settings` [R1A]).
  - **Failure & Recovery States:** PO views display 3-part quantity bars (`Accepted`, `Damaged/Rejected`, `Remaining`) + amendment/correction drawers; deactivation `409` modals render direct clickable links to blocking orders/POs or one-click Reactivate; `410 IDEMPOTENCY_RECORD_EXPIRED` prompts fetch the existing resource cleanly via `resourceId`.
  - **Non-Blocking Backlog Hygiene:** Unused `gsap`/`motion` deps and obsolete `frontend/scripts/legacy/*.cjs` + unreferenced `verification_evidence/` PNGs (excluding `demo_environment/` cited by `docs/DEMO_ENVIRONMENT.md:216` until repointed) remain queued post-R1 (`REMOVE LATER`), never blocking R1A.

---

## 11. Testing and Quality Strategy

- **Repository Inventory Baseline *(Present in Repo — Not Executed or Functionally Verified in This Documentation Phase)*:** Static repository inspection counts **70 backend JUnit/Testcontainers test classes** (`backend/src/test/java`) and **14 frontend Vitest test files** (`frontend/src`), with CI workflow definitions in `.github/workflows/ci.yml` (`./mvnw clean verify -B` under `SPRING_PROFILES_ACTIVE=test`, `npx oxlint`, `npm test`, `npm run build`) and browser script `frontend/scripts/m13-browser-acceptance.mjs`. These are strictly **static inventory counts**, not execution pass claims.
- **Mandatory Automated Test Additions (`R1A` & `R1B` — Approved Future Test Suites, Real PostgreSQL 16 Testcontainers + Vitest):**
  1. **Transaction & Option A Outcomes:** Atomic `201`/ledger/audit commit; deterministic `409`/`422` storing cached idempotency failure with zero domain writes, `rollbackOnly == false`, zero `UnexpectedRollbackException`, and zero stale Hibernate Session flush; `40P01` rollback erasing claim & retrying cleanly; replay hits exiting before domain logic.
  2. **Concurrent Cross-PO Supplier Reference Race (`ExecutorService` + `CountDownLatch`):** Two concurrent receipts on distinct `PO-1` & `PO-2` for same `(org, supplier_id)` with `"CHALLAN-99"` → strictly 1 `201` + 1 cached `409`, zero orphaned balance/ledger/audit writes, clean replay on loser's key.
  3. **Concurrency Lock Matrix (`CountDownLatch`):** Parallel `receiveStock`/`receiveGoods`/`createPO`/`submitPO`/`createOrder` vs `deactivateProduct`/`Warehouse`/`Supplier`; `A↔B` transfers; `reserve` vs `release`/`expire`.
  4. **Decimal Quantities & UOM:** Fractional (`12.5 KG`), discrete rejection (`0.5 PCS`), pack conversion (`24 BOX × 12 PCS = 288 PCS`), pre-DB rejection of 5th decimal (`10.12345`), immutable `base_uom`/`allow_fractional` once used.
  5. **PO Amendment, Receiving & Correction Parity:** 5-case receiving limit matrix; `RECEIVED → amend → PARTIALLY_RECEIVED → RECEIVED` keeping `first_completed_at`; Case 1 available reversal & Case 2 blocked investigation logging `RECEIPT_CORRECTION_BLOCKED` strictly once; SQL ledger & PO counter parity proof.
  6. **Invitation Outbox & Workers:** `Mailpit` SMTP integration test, `SKIP LOCKED` claim lease timeout recovery, stale `generation` token invalidation, double-accept `409`, `@Profile("!test")` + `ContextClosedEvent` worker shutdown checks.
  7. **RBAC & Frontend Gates:** Cross-org isolation + `29` permission tests (including `procurement:correct_receipt` & `reservation:release`, plus updating `AuditLogApiIntegrationTest.java:214` & `RolePermissionsTest.java:34` to assert `VIEWER → 403 Forbidden` on `/api/audit-logs`); Vitest suite for canonical decimal-string rendering, `Idempotency-Key` wiring, PO breakdown badges, and `oxlint`/`vite build`.

---

## 12. Deployment and Operations

- **Container & Network Architecture (Verified in `docker-compose.prod.yml`, `docker-compose.staging.yml`, `backend/Dockerfile`, `frontend/Dockerfile`):**
  - **3 Isolated Docker Networks (`ADR-014`):** `stockguard-public` (Nginx `1.27-alpine` SPA + TLS proxy → app port `8080`), `stockguard-app-db` (internal bridge connecting non-root Temurin 21 JRE container to `postgres:16-alpine`), `stockguard-monitoring` (internal bridge exposing management port `8081` for Prometheus basic-auth scraping of `/actuator/prometheus`).
  - *(Note: `docker-compose.prod.yml:41` / `backend/Dockerfile:3` comments mention Spring Boot 3, while `backend/pom.xml:10` builds on Spring Boot `4.1.2`.)*
  - **R1B Dev Compose Extension:** Add optional **Mailpit** container (`SMTP 1025` / Web UI `8025`) strictly to local development compose for safe non-external email testing; production injects external SMTP/provider secrets via environment variables.
- **Health Checks, Workers & Observability:**
  - Liveness/readiness probes served on `/actuator/health/liveness` & `/actuator/health/readiness` (`application.yml:289-299`).
  - Background workers (`ReservationExpirationWorker`, `ScheduledReconciliationWorker`, plus planned `EmailOutboxWorker`, `IdempotencyCleanupWorker`) run `@Profile("!test")` with graceful `ContextClosedEvent` flags and PostgreSQL `SKIP LOCKED` / advisory locks.
  - **Verified Metric Alignment:** `backend/src/main/java/com/stockguard/infrastructure/metrics/StockGuardMetrics.java` registers `stockguard.reconciliation.discrepancies.active` and `stockguard.reservations.expired.total`; `prometheus/alerts.yml` uses their corresponding Prometheus names, and `backend/src/test/java/com/stockguard/infrastructure/ObservabilitySecurityIntegrationTest.java` verifies that the secured scrape output exposes both aligned metrics.
- **Backup, Recovery & Operational Honesty:** `scripts/backup-db.{sh,ps1}` (`pg_dump -Fc`) and guarded `scripts/restore-db.{sh,ps1}` exist in repository alongside sample backup file `backups/stockguard_backup_20261119_154157.dump` and local staging certs. Repository evidence confirms containerized staging/prod recipes are authored, **not** that a live remote cloud cluster or Alertmanager endpoint is currently provisioned or running.

---

## 13. Consolidated Decision Register

Only genuinely unresolved business or R2-deferred decisions remain below; already-approved engineering/policy rules (including canonical decimal-string API contracts, DB fractional/immutability triggers, and `ADMIN`/`MANAGER`-only `audit:view` alignment) are locked in Sections 1–12.

| ID | Exact Question / Assumption | Alternatives | Recommended Default | Technical & Product Consequences | Blueprint Sections Affected | Blocks Implementation? |
|---|---|---|---|---|---|---|
| **`DEC-01`** | **Supplier-Reference Namespace Assumption:** Should delivery challan / packing-slip references and vendor invoice numbers share a single `supplier_reference` uniqueness namespace per `(organization_id, supplier_id)` in R1B? | **A.** Single shared `normalized_supplier_reference` namespace on `goods_receipts` (`uq_goods_receipts_org_supplier_ref`).<br>**B.** Add `supplier_reference_type` (`CHALLAN \| INVOICE \| PACKING_SLIP`) and include it in the partial unique index. | **Option A** (delivery challan / packing-slip reference is primary in R1B; vendor invoice reconciliation deferred to R2 if needed). | Keeps R1B schema/UX focused at the receiving dock (`INSERT ... ON CONFLICT DO NOTHING RETURNING id`). **Unresolved Business Assumption:** assumes a vendor does not issue identical bare numbers across both a challan and a separate receipt's invoice without prefixes. | §4.3, §7 | **No** (trivial column extension in `V6` if pilots need split types) |
| **`DEC-02`** | **Legacy `users.full_name` Migration Policy (`R1B`):** How should existing pre-R1B `users` rows lacking `full_name` be populated when `V6` adds `users.full_name`? | **A.** Nullable `VARCHAR(255)` in DB with email local-part UI display fallback for pre-existing rows, while enforcing non-blank `fullName` on `/register` & `/invitations/accept`.<br>**B.** SQL backfill (`split_part(email, '@', 1)`) + `NOT NULL`. | **Option A** (nullable DB column + strict application validation on all new user creation/invite acceptance). | Preserves clean migration compatibility for existing fixtures while enforcing display names on all newly onboarded team members. | §2, §8 | **No** |
| **`DEC-03`** | **R2 Costing Policy (Deferred Roadmap Decision):** Which inventory costing valuation method will R2 Valuation (`REPORTS_VIEW`) adopt? | **A.** Moving Weighted Average Cost (`AVCO`).<br>**B.** FIFO Receipt Cost Layers. | **Deferred strictly to R2 Costing ADR** (`R1B` records immutable `unit_cost` snapshots supporting either model). | Avoids unvalidated accounting assumptions in R1 while guaranteeing all raw cost inputs exist cleanly when R2 begins. | §2, §7 | **No** (R2 only) |
