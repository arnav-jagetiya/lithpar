# STOCKGUARD — R1A Implementation Execution Plan

| Field | Value |
|---|---|
| **Status** | Implementation-Ready Plan (Pre-Code Freeze Gate Passed) |
| **Release Scope** | **R1A — Integrity & Core Operational Correctness** |
| **Authoritative Reference** | [ENGINEERING_BLUEPRINT.md](../../architecture/ENGINEERING_BLUEPRINT.md) (`v1.1.0`) |
| **Canonical Baseline** | `stockguard-reconstructed-candidate` · `main` · `0a3f8c4d51654b1f37deadc95b12b239e2c0653f` |
| **Sibling R1A Deliverables** | [R1A_TASK_BACKLOG.md](R1A_TASK_BACKLOG.md) · [R1A_MIGRATION_PLAN.md](R1A_MIGRATION_PLAN.md) · [R1A_VERIFICATION_MATRIX.md](R1A_VERIFICATION_MATRIX.md) |

---

## 1. Executive Objective & Strict R1A Boundaries

R1A transforms STOCKGUARD's verified baseline (`V1`–`V4`) into a rock-solid foundational inventory core aligned with Blueprint v1.1 **without** pulling R1B, R2, or R3 scope forward.

- **In Scope (R1A):** Fixed-precision `NUMERIC(19,4)` quantities & canonical decimal-string API JSON (`ADR-015`); immutable `base_uom` + `allow_fractional` with PostgreSQL triggers + `reorder_threshold`; Organization `default_currency` & `timezone`; `OperationOutcome<T>` transaction model (no savepoints) (`ADR-007`); mandatory `Idempotency-Key`, typed canonical SHA-256 hashing, 7d replay / 365d compact tombstone retention & purge worker; `InventoryService` outer `REQUIRES_NEW` retry loop & `Warehouse → Product → Balance` `FOR SHARE` lock closure (`ADR-003`); race-safe Product/Warehouse deactivation + reactivation + audit coverage; `uq_reservations_active_per_order` partial index + `POST /api/reservations/{id}/release` (`ADR-005`); retiring unreachable `FULFILLING` from active R1 flow + adding `EXPIRED` pipeline count in `DashboardService`; `ReservationExpirationWorker` test/shutdown hardening; strict `ADMIN`/`MANAGER`-only `audit:view` RBAC remediation & `AuthProvider.tsx:250` phantom permission cleanup; frontend `Idempotency-Key` & decimal/currency/timezone wiring; OpenAPI & Prometheus alert name alignment.
- **Explicitly Excluded (Deferred to R1B / R2 / R3):** `suppliers`, `purchase_orders`, `goods_receipts`, `goods_receipt_corrections`, `organization_invitations`, `email_outbox`, `users.full_name` (`R1B`); CSV imports/exports, cycle counting, costing/valuation (`REPORTS_VIEW`), RMA returns (`R2`); `api_clients`, webhooks, distributed rate limiter, optional `FULFILLING` (`R3`); non-blocking cleanup of unused `gsap`/`motion` npm deps & `frontend/scripts/legacy/*.cjs` (`REMOVE LATER`).

---

## 2. Verified Implementation Baseline Assessment

| Component / Module | Current Repository Evidence (`0a3f8c4d...`) | Disposition in R1A |
|---|---|---|
| **DB Schema (`V1`–`V4`) & Dual Roles** | Dual-role init `01-init-roles.sh`; 16 core + auth + discrepancy tables; append-only `V2` triggers; `BIGINT` stock columns; `uq_reservations_org_order` blocks re-reservation (`V1:240`). | **Retain & Evolve (`V5` / `V5.1`):** Widen quantity cols to `NUMERIC(19,4)`, add org/product/idempotency cols, partial indexes, UOM/fractional triggers. |
| **`IdempotencyService.java`** | Joins outer TX (`Propagation.REQUIRED`); silently skips null keys (`L92-95`); unnormalized JSON SHA-256 (`L248-260`); throws unchecked `RuntimeException` inside action. | **Refactor:** Reject missing key (`400`), normalize typed JSON tree, implement `OperationOutcome<T>` 4xx commit without savepoints, 7d/365d retention & purge worker. |
| **`InventoryService.java`** | Class `@Transactional` (`L30`); validates product/warehouse active **before** `idempotencyService.execute` without `FOR SHARE` (`L94,387-401`); `long` arithmetic. | **Refactor:** Non-transactional retry orchestrator + `TransactionTemplate(REQUIRES_NEW)`, move `Warehouse → Product FOR SHARE` inside TX, switch to `OperationOutcome<T>` + `BigDecimal`. |
| **`OrderService`, `ReservationService`, `TransferService`** | Already use `TransactionTemplate(REQUIRES_NEW)` + 3 retries + canonical locking (`OrderService`, `TransferService`, `ReservationService`). Load some JPA entities (`orderRepository`, `orderItemRepository`, `warehouseRepository`) read-only; throw unchecked exceptions on rejections; `OrderStatus.FULFILLING` declared (`OrderStatus.java:9`) unused. | **Refactor & Extend:** Migrate `long → BigDecimal`, return `OperationOutcome<T>`, ensure all validation locks run strictly via pure JDBC prior to writes, add `releaseReservation`, retire `FULFILLING` from active UI/API flows, enforce `external_order_reference` partial index. |
| **`ReservationExpirationService` / `Worker`** | Worker misses `@Profile("!test")` & `ContextClosedEvent`; service calls redundant second `lockOrder` (`L228`). | **Harden:** Add `@Profile("!test")`, `ContextClosedEvent` `AtomicBoolean`, remove redundant lock, migrate `long → BigDecimal`. |
| **`ProductService` & `WarehouseService`** | JPA `save()` with `@Transactional`; `Product.activate()` exists (`Product.java:99`) unexposed; zero balance/order locks or checks on deactivate; zero `audit_logs` writes. | **Refactor & Extend:** Add `FOR NO KEY UPDATE` locks, `inventory_balances FOR SHARE` + lock-free `PENDING` order checks, `POST .../activate`, `base_uom`/`allow_fractional`/`reorder_threshold`, audit events (`PRODUCT_*`, `WAREHOUSE_*`). |
| **`DiscrepancyController.triggerReconciliation`** | Runs two separate TXs (`reconcile` then `syncDiscrepancies`), incrementing `consecutive_detection_count` with no `Idempotency-Key` (`DiscrepancyController.java:44-51`). | **Fix:** Add mandatory `Idempotency-Key` wrapper so duplicate triggers replay cleanly without double-incrementing detection counts. |
| **`DashboardService` & `JdbcDashboardOperations`** | `OrderPipelineSummary` omits `EXPIRED`; aggregates use `long`. | **Extend:** Add `expiredCount`, widen aggregates to `BigDecimal`. |
| **Security & RBAC (`Permission`, `RolePermissions`)** | 24 perms (`RESERVATION_RELEASE` unused); `RolePermissions.java:82` grants `AUDIT_VIEW` to `VIEWER` contradicting `role-permission-matrix.md:56,88` & `AuditLogController.java:24` Javadoc. `Organization` lacks currency/timezone endpoints. | **Fix & Extend:** Revoke `AUDIT_VIEW` from `VIEWER` + update `RolePermissionsTest`/`AuditLogApiIntegrationTest`; expose `PATCH /api/organizations/current/settings`; include org `defaultCurrency`/`timezone` in auth context DTOs. |
| **Observability (`StockGuardMetrics` vs `alerts.yml`)** | Micrometer dot-notation meters (`StockGuardMetrics.java:70-250`) drift from `prometheus/alerts.yml` Prometheus names. | **Align:** Verify scraped Prometheus names on `/actuator/prometheus` and update `alerts.yml` / `monitoring-and-alerting.md` in `M8`. |
| **Frontend (`frontend/src`)** | React 19 + TS + Tailwind v4 Mineral & Signal (`index.css`); `AuthProvider.tsx:250` has phantom `'organization:manage'` + grants `'audit:view'` to `VIEWER`; `api/*.ts` omit `idempotencyKey`; `types/*.ts` use `number` quantities; `OrdersPage.tsx` shows `FULFILLING`; zero `/organizations/current/settings` or reservation release UI. | **Refactor & Extend:** Add decimal string `formatQty`/input parsing utilities, wire `Idempotency-Key` in mutation API helpers, add Org Settings view, Product UOM/fractional/reorder controls, Product/Warehouse reactivate & `409` dependency recovery modals, Reservation release action, `EXPIRED` dashboard card, sync RBAC guards. |

---

## 3. Milestone Execution Sequence (`M1` → `M8`)

```mermaid
flowchart LR
    M1["M1: Schema & Triggers (V5, V5.1)"] --> M2["M2: Shared Core (BigDecimal, OperationOutcome, Idempotency, Auth/Org)"]
    M2 --> M3["M3: Catalog & Inventory Integrity (Products, Warehouses, InventoryService, Reconciliation Trigger)"]
    M3 --> M4["M4: Orders, Reservations & Transfers (BigDecimal, Release API, Workers, Dashboard)"]
    M4 --> M5["M5: Backend Verification Suite (Testcontainers Concurrency & Parity)"]
    M2 --> M6["M6: Frontend Foundation (Types, API Client, RBAC, Decimal/TZ Formatters)"]
    M4 --> M6
    M6 --> M7["M7: Frontend Operational Workflows & Vitest"]
    M5 --> M8["M8: OpenAPI, Alerts, Docker & R1A Release Gate"]
    M7 --> M8
```

- **M1 — Database Foundation (`V5` & `V5.1`):** Schema widening to `NUMERIC(19,4)`, `organizations` currency/timezone, `products` UOM/fractional/reorder, `idempotency_records` state/tombstone, partial indexes (`uq_reservations_active_per_order`, `uq_orders_external_ref_active`), UOM immutability & fractional-enforcement PostgreSQL triggers, backfill/compatibility integration tests.
- **M2 — Shared Core Architecture:** `NumericQuantityValidator`, Jackson canonical plain-decimal serializer & typed canonical digest helper, `OperationOutcome<T>` framework, upgraded `IdempotencyService` (no savepoints, mandatory keys, `410` expired tombstones) + `IdempotencyCleanupWorker`, `OrganizationSettings` endpoint (`default_currency`, `timezone`), `Permission`/`RolePermissions` (`VIEWER` `audit:view` fix), `AuditAction`/`AuditEntityType` catalog additions.
- **M3 — Catalog & Stock Core:** Race-safe `ProductService` & `WarehouseService` (`FOR NO KEY UPDATE`, `inventory_balances FOR SHARE` + lock-free `PENDING` order checks, `activate` endpoints, actionable `409` payloads, audit events), `InventoryService` refactor into non-transactional retry loop + single `REQUIRES_NEW` `OperationOutcome` + `Warehouse → Product → Balance` locks, idempotent `/reconciliation/trigger`.
- **M4 — Orders, Reservations, Transfers & Workers:** `TransferService`, `OrderService`, `ReservationService`, `ReservationExpirationService`, and `DashboardService` refactored cleanly to `BigDecimal` + `OperationOutcome<T>` + pure-JDBC validation; add `POST /api/reservations/{id}/release` (`+ /api/orders/{id}/release`); remove `FULFILLING` from active flows; add `EXPIRED` pipeline count; harden `ReservationExpirationWorker`; update `DemoEnvironmentSeeder`.
- **M5 — Comprehensive Backend Integration & Concurrency Verification:** Full PostgreSQL 16 Testcontainers suites covering `OperationOutcome` determinism, zero `UnexpectedRollbackException` / zero Hibernate leak, lock-matrix `CountDownLatch` races, triggers, and ledger parity.
- **M6 — Frontend Contracts, Context & Formatting Layer:** Update TS domain types (`string` decimal quantities, `Organization` settings, canonical 5 `OrderStatus`), `apiClient` + per-action `Idempotency-Key` management, `AuthProvider` (`audit:view` & `'organization:manage'` fix, server permission hydration), `formatQuantity` / `formatCurrency` / `formatDateTimeInOrgTz` utilities.
- **M7 — Frontend Operational Workflows & Vitest Gates:** Upgrade `DashboardPage`, `ProductsPage` (`baseUom`, `allowFractional`, `reorderThreshold`, activate + `409` blocking order links), `WarehousesPage` (activate + `409` recovery), `InventoryPage`, `OrdersPage` (remove `FULFILLING`, reserve/release/re-reserve), `ReservationsPage` (manual release), `TransfersPage`, `TeamPage` / new `OrgSettingsPage`; align & expand Vitest tests.
- **M8 — OpenAPI, Observability & R1A Release Gate:** Synchronize `docs/api/openapi.yaml` (all R1A routes, mandatory `Idempotency-Key`, decimal string schemas, `409`/`410`/`422`), align `prometheus/alerts.yml` with `StockGuardMetrics`, run full CI verification & Docker smoke build.

---

## 4. Backend Architecture Implementation Plan (Phase 5 Mapping)

1. **Transaction & Proxy Discipline (Strict Preservation of Blueprint §5):**
   - `JpaTransactionManager` remains sole `PlatformTransactionManager` (`open-in-view: false`).
   - Mutating services (`InventoryService`, `OrderService`, `ReservationService`, `TransferService`, `DiscrepancyController`/`Service` trigger wrapper) remove any outer class-level `@Transactional` from retry orchestrators. Each attempt opens one `TransactionTemplate(TransactionDefinition.PROPAGATION_REQUIRES_NEW)` wrapping `(IdempotencyService.claimOrReplay [REQUIRED] → Pure JDBC Locked Validation → OperationOutcome<T> branch → IdempotencyService.complete)`.
   - Controllers unwrap `OperationOutcome<T>` / `IdempotentResponse` (`ResponseEntity.status(status).body(...)`) so deterministic `4xx` responses never re-enter `GlobalExceptionHandler` or set `rollbackOnly`. Only infrastructure/DB failures escape `TransactionTemplate` for full rollback & retry (`maxAttempts = 3` on `40P01`/`40001`).
   - *(Note on `ProductService` / `WarehouseService` / `OrganizationMembershipService`: Keep `@Transactional` with `FOR NO KEY UPDATE` + `OperationOutcome`/clean exceptions since deactivate/activate PUT/toggles don't require idempotency response caching; optional `POST` master creates rely on SKU/Code uniqueness.)*
2. **Audit Events Added (`AuditAction` / `AuditEntityType`):**
   - Add `PRODUCT`, `WAREHOUSE`, `ORGANIZATION` to `AuditEntityType`.
   - Add `PRODUCT_CREATED`, `PRODUCT_UPDATED`, `PRODUCT_ACTIVATED`, `PRODUCT_DEACTIVATED`, `WAREHOUSE_CREATED`, `WAREHOUSE_UPDATED`, `WAREHOUSE_ACTIVATED`, `WAREHOUSE_DEACTIVATED`, `ORGANIZATION_SETTINGS_UPDATED`, and `RECONCILIATION_TRIGGERED` (if audited) to `AuditAction`. Fix `AuthenticationService.register` (`L247-253`) so initial admin membership audit joins the registration transaction cleanly instead of catching & swallowing failures.
3. **Background Workers:**
   - `ReservationExpirationWorker`: Add `@Profile("!test")` and `ApplicationListener<ContextClosedEvent>` (`AtomicBoolean isShuttingDown`); remove redundant `lockOrder` (`ReservationExpirationService.java:228`).
   - `IdempotencyCleanupWorker`: New `@Component`, `@Profile("!test")`, implements `ApplicationListener<ContextClosedEvent>`, runs daily/configurable bounded batch (`LIMIT 1000`) pruning `COMPLETED → EXPIRED_TOMBSTONE` (`response_body = NULL` past `expires_at`) and deleting rows past `tombstone_expires_at`.

---

## 5. Frontend Implementation Plan (Phase 6 Route-by-Route Backlog)

| Route / Area | Contract Mismatch Identified | Required R1A Changes |
|---|---|---|
| **API Client (`src/api/*.ts`, `types/*.ts`)** | `orders.ts`, `transfers.ts`, `reconciliation.ts` drop `idempotencyKey`; `products.ts`/`warehouses.ts`/`reservations.ts` lack `activate`/`release`; `types/*.ts` type quantities as `number` & include `FULFILLING`; missing `expireCount` on dashboard. | Generate UUIDv4 `Idempotency-Key` per action submission (persisting across automatic retry/manual retry until form edit/completion); switch DTO quantity types to `string`; handle `409` blocking details & `410` `resourceId` recovery. |
| **`AuthProvider.tsx` & `Sidebar.tsx`** | `AuthProvider.tsx:250` injects phantom `'organization:manage'`; `L249,290` grants `'audit:view'` to `VIEWER`; org context lacks `defaultCurrency` / `timezone`. | Remove phantom `'organization:manage'`; remove `'audit:view'` from `VIEWER` fallback & hydrate authorities strictly from `/api/auth/me` + `/api/auth/switch-org`; store active org `defaultCurrency` & `timezone`. |
| **`DashboardPage.tsx` (`/app`)** | Missing `EXPIRED` order count card/segment; stock KPIs format raw `number` without decimal/UOM awareness. | Add `EXPIRED` order metric (`OrderPipelineSummary.expiredCount`), use `formatDecimal` tabular numerals & org timezone timestamps. |
| **`ProductsPage.tsx` (`/app/products`)** | Lacks `baseUom`, `allowFractional`, `reorderThreshold`, `activate` button, and blocked `409` resolution modal. | Add `baseUom` select + `allowFractional` toggle (locked once stock/orders exist with tooltip explanation) + `reorderThreshold`; add `Activate` toggle; render actionable `409` conflict drawer linking directly to blocking `Orders` or `Inventory` stock. |
| **`WarehousesPage.tsx` (`/app/warehouses`)** | Lacks `activate` button and `409` active stock conflict modal. | Add `Activate` toggle; render `409` conflict breakdown linking directly to `TransfersPage` / `InventoryPage` to clear balances before archive. |
| **`InventoryPage.tsx` (`/app/inventory`)** | Raw integer inputs/tables (`step="1"`), ignores SKU `allowFractional` & `baseUom`. | Display `baseUom` unit tags (`12.5 KG`, `24 BOX`); validate decimal step (`1` if discrete, `0.0001` if fractional) client-side alongside server errors; wire `Idempotency-Key`. |
| **`OrdersPage.tsx` (`/app/orders`) & `ReservationsPage.tsx`** | Shows defunct `FULFILLING` badge & filter; lacks manual `Release Reservation` action & `re-reserve` flow after release; currency defaults hardcoded. | Remove `FULFILLING` badge/filter option (`OrdersPage.tsx:220-221,306`); default new-order currency to `org.defaultCurrency`; format amounts using `order.currency`; add **Release Hold** button (`reservation:release`) on `PENDING` active reservations & enable re-reserve CTA. |
| **`TransfersPage.tsx`, `ReconciliationPage.tsx`, `AuditLogsPage.tsx`** | Missing `Idempotency-Key` on transfer & recon trigger; timestamps use browser local time rather than `org.timezone`; `AuditLogsPage` accessible to `VIEWER` fallback. | Pass `Idempotency-Key` on `createTransferApi` & `triggerReconciliationSweepApi`; format timestamps in `org.timezone` with zone indicator; restrict `audit:view` nav/route to `ADMIN` & `MANAGER`. |
| **Org Settings (`/app/settings` or tab on `TeamPage.tsx`)** | No UI exists to configure `defaultCurrency` or `timezone`. | Add `ADMIN`-guarded Organization Settings panel calling `PATCH /api/organizations/current/settings`. |

---

## 6. Consolidated Risk and Decision Register

| ID | Risk / Open Item | Classification | Recommended Resolution & Consequence |
|---|---|---|---|
| **`R1A-RISK-01`** | **V5 `NUMERIC(19,4)` & JSON Decimal-String Cutover Touches ~60 Test Files:** Changing DTO quantity fields from `Long`/`number` to `BigDecimal`/`decimal string` breaks existing test assertions (`OrdersPage.test.tsx`, `InventoryPage`, JUnit integration specs) during transition. | **Must resolve within R1A** | Execute `M1 → M4` and `M6 → M7` atomically per domain boundary (`T-03`, `T-04`, `T-13`, `T-18`) before running `M5`/`M8` full regression gates; zero runtime data risk (`BIGINT → NUMERIC(19,4)` lossless). |
| **`R1A-RISK-02`** | **Mandatory `Idempotency-Key` Breaks Existing MockMvc/API Tests & Scripts:** Existing `OrderCoreIntegrationTest`, `TransferIdempotencyIntegrationTest`, etc., may call POST endpoints without `Idempotency-Key`. | **Must resolve within R1A** | Add test helper `TestIdempotency.nextKey()` across affected MockMvc/RestTestClient suites while keeping explicit negative tests verifying `400 IDEMPOTENCY_KEY_REQUIRED` when absent. |
| **`R1A-RISK-03`** | **`RolePermissions.java:82` & `AuditLogApiIntegrationTest.java:214` Conflict:** Two existing tests assert `VIEWER` holds `audit:view`, contradicting `role-permission-matrix.md`. | **Must resolve within R1A** | Update `RolePermissions.java`, `AuthProvider.tsx`, `AuditLogApiIntegrationTest.java:214`, and `RolePermissionsTest.java:34` in `T-07` to assert `VIEWER → 403 Forbidden`. |
| **`R1A-RISK-04`** | **Legacy `alerts.yml` vs `StockGuardMetrics` Naming Mismatch:** Existing Prometheus alerts reference `stockguard_reconciliation_discrepant_balances_total` instead of registered `stockguard.reconciliation.discrepancies.active` (`_detected`). | **Must resolve within R1A** | Align `prometheus/alerts.yml` in `M8` (`T-23`) verified against real `/actuator/prometheus` scrape output. |
| **`R1A-DEC-01`** | **Canonical UOM Pre-Seeding Value for Legacy Demo/Existing SKUs (`allow_fractional`):** All pre-existing `V1`–`V4` products default to `base_uom = 'UNIT'`, `allow_fractional = FALSE`. Should demo seed (`DemoEnvironmentSeeder`) include at least 1 fractional SKU (e.g., `'KG'`, `allow_fractional = true`) for showcase visibility? | **Recommended inside R1A (`DemoEnvironmentSeeder`)** | **Recommended default:** Add 1 bulk raw-material SKU (`KG`, `allow_fractional = true`) in `DemoEnvironmentSeeder` (`dev`/demo profiles) while backfilling all existing DB products cleanly to `('UNIT', FALSE)` in `V5`. |
| **`R1A-DEBT-01`** | Unused `gsap`/`motion` npm packages, 6 `frontend/scripts/legacy/*.cjs` scripts, and 111 `verification_evidence/` PNGs (`docs/DEMO_ENVIRONMENT.md:216` cites `demo_environment/`). | **Can defer to R1B/R2 (Non-blocking tech debt)** | Exclude from R1A critical path per Blueprint & Policy. |
| **`R1A-DEBT-02`** | `users.full_name` addition (`DEC-02`), `supplier_reference` namespace (`DEC-01`), R2 Costing (`DEC-03`), distributed rate limiting (`R3`). | **Can defer to R1B/R2/R3** | Preserved cleanly outside R1A boundary. |

---

## 7. Release Acceptance Criteria (Phase 8 Gate)

R1A is **complete** only when ALL gates pass simultaneously (compilation alone is insufficient):
1. **Functional & UI Acceptance:** All 12+ R1A user workflows work end-to-end across Web UI & REST API: decimal (`12.5 KG`) and discrete (`10 PCS`) movements, manual reservation release + re-reserve on `PENDING` orders, product/warehouse reactivate & `409` deactivation conflict recovery links, org currency/timezone settings persistence, `EXPIRED` orders shown cleanly in dashboard, zero `FULFILLING` states in active UI.
2. **Data Integrity & Database Invariants:** Flyway `V1`→`V5`→`V5.1` migrates cleanly on empty and pre-populated `V4` PostgreSQL 16 DBs; `sum(ledger) == balances` holds post-suite; PostgreSQL triggers block fractional writes for discrete SKUs & disallow `base_uom`/`allow_fractional` edits after history exists.
3. **Concurrency & Transaction Integrity:** All Testcontainers `CountDownLatch` suites pass with zero `UnexpectedRollbackException`, zero leaked Hibernate session state, deterministic `4xx` idempotency caching (`COMPLETED`), `410` expired tombstone behavior, 3-retry `REQUIRES_NEW` transient deadlock recovery, and zero deactivation races.
4. **Security & RBAC:** `ADMIN`/`MANAGER` only on `audit:view` (`VIEWER → 403`), cross-tenant `X-Organization-Id` spoofing returns `403`, missing `Idempotency-Key` returns `400`, zero phantom `'organization:manage'` in frontend.
5. **Contract & Build Gates:** `docs/api/openapi.yaml` matches controllers & DTOs; `./mvnw clean verify -B` (`test` & Testcontainers profiles), `npx oxlint`, `npm test`, `npm run build`, and `docker compose -f docker-compose.prod.yml config` succeed cleanly; `prometheus/alerts.yml` matches `/actuator/prometheus`.
