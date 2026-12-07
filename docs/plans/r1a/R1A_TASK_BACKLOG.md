# STOCKGUARD — R1A Dependency-Ordered Implementation Task Backlog

| Field | Value |
|---|---|
| **Release Scope** | **R1A** (23 Tasks across Milestones `M1`–`M8`) |
| **Execution Plan** | [R1A_IMPLEMENTATION_PLAN.md](R1A_IMPLEMENTATION_PLAN.md) |
| **Migration Spec** | [R1A_MIGRATION_PLAN.md](R1A_MIGRATION_PLAN.md) |
| **Verification Matrix** | [R1A_VERIFICATION_MATRIX.md](R1A_VERIFICATION_MATRIX.md) |
| **Blueprint Authority** | [ENGINEERING_BLUEPRINT.md](../../architecture/ENGINEERING_BLUEPRINT.md) |

---

## Milestone M1 — Database Schema & Trigger Foundation

### `R1A-M1-01` — Author Flyway `V5` R1A Schema, Decimal Widening & Partial Indexes
- **1. Task ID / Milestone:** `R1A-M1-01` (`M1`) — **[IMPLEMENTED]**
- **3. Objective:** Migrate database schema from `V4` to `V5` supporting `NUMERIC(19,4)` quantities, organization currency/timezone, product UOM/fractional/reorder fields, partial reservation & external order indexes, and two-tier idempotency states.
- **4. Current Repo State:** Baseline `V1`–`V4` migrations preserved; `V5__r1a_decimal_uom_org_settings_and_idempotency.sql` added cleanly over `V4`.
- **5. Affected Files:** `backend/src/main/resources/db/migration/V5__r1a_decimal_uom_org_settings_and_idempotency.sql` (new), plus minimal `M1` schema-validation compatibility updates on `InventoryBalance.java`, `OrderItem.java`, `ReservationAllocation.java`, `ReconciliationDiscrepancyEntity.java`, `IdempotencyService.java` (`state = 'COMPLETED'` alignment), `FlywayMigrationAndSchemaValidationTest.java`, `DatabaseIntegrityIntegrationTest.java`, and `DatabaseV5SchemaIntegrityIntegrationTest.java` (new).
- **6. Required Work:** Implement DDL per [R1A_MIGRATION_PLAN.md §2](R1A_MIGRATION_PLAN.md#2-detailed-specification--migration-v5) (`organizations`, `products`, `order_items`, `orders`, `reservations`, `inventory_balances`, `inventory_ledger_entries`, `reservation_allocations`, `transfer_items`, `reconciliation_discrepancies`, `idempotency_records`) with `DEFAULT (CURRENT_TIMESTAMP + INTERVAL '365 days')` on `tombstone_expires_at`.
- **7. Dependencies:** Approved Blueprint & Migration Plan.
- **8. DB Implications:** Acquires `ACCESS EXCLUSIVE` table rewrite locks on widened tables; lossless `BIGINT → NUMERIC(19,4)`.
- **9. API/Frontend Implications:** Hibernate `ddl-auto: validate` requires immediate `NUMERIC(19,4)` `BigDecimal` mapping on the 4 mapped JPA entities (`InventoryBalance`, `OrderItem`, `ReservationAllocation`, `ReconciliationDiscrepancyEntity`); backward-compatible `long` bridge constructors/getters keep `M2`–`M4` services and tests intact until `M2-01`/`M3`/`M4` decimal cutover.
- **10. Security/Integrity:** Dual-role ownership (`OWNER_DB_USER`); zero permissive nulls on currency/timezone/UOM.
- **11. Required Tests:** `FlywayMigrationAndSchemaValidationTest`, `DatabaseIntegrityIntegrationTest`, and `V4 → V5 → V5.1` backfill/constraint checks (`DatabaseV5SchemaIntegrityIntegrationTest`).
- **12. Acceptance Criteria:** `V5` applies cleanly on empty & seeded `V4` PostgreSQL 16 DBs; all existing rows preserve exact numeric values (`N.0000`) & org `'USD'`/`'Asia/Kolkata'`; Hibernate `ddl-auto: validate` passes cleanly.
- **13. Verification:** `./mvnw test -Dtest=FlywayMigrationAndSchemaValidationTest,DatabaseIntegrityIntegrationTest,DatabaseV5SchemaIntegrityIntegrationTest`.
- **14. Risks/Rollback:** Fail preflight if dev DB contains duplicate active `external_order_reference`; restore via `pg_restore` backup (`R1A_MIGRATION_PLAN.md §2.2`).

### `R1A-M1-02` — Author Flyway `V5.1` PostgreSQL Quantity & UOM Immutability Triggers
- **1. Task ID / Milestone:** `R1A-M1-02` (`M1`) — **[IMPLEMENTED]**
- **3. Objective:** Enforce `products.{base_uom, allow_fractional}` immutability and discrete integer quantity rules at the PostgreSQL layer across JPA, JDBC, and raw SQL writers.
- **4. Current Repo State:** `V2` enforces ledger/audit append-only triggers; zero UOM or fractional DB guards exist; `ProductService` writes via JPA.
- **5. Affected Files:** `backend/src/main/resources/db/migration/V5_1__r1a_quantity_precision_and_uom_triggers.sql` (new).
- **6. Required Work:** Add `prevent_used_product_uom_or_fractional_change()` and `enforce_product_fractional_quantity_policy()` (`SELECT allow_fractional ... FOR SHARE` on parent product) per [R1A_MIGRATION_PLAN.md §3](R1A_MIGRATION_PLAN.md#3-detailed-specification--migration-v51-database-triggers).
- **7. Dependencies:** `R1A-M1-01`.
- **8. DB Implications:** Lightweight row-level trigger overhead on product/quantity DML.
- **9. API/Frontend Implications:** Prevents silent DB bypasses; Java layer maps SQLSTATE cleanly or rejects pre-DB.
- **10. Security/Integrity:** Closes `ProductService` JPA & `DemoEnvironmentSeeder` bypass gaps.
- **11. Required Tests:** Direct SQL trigger violation tests (`0.5` on discrete SKU → `23514`; `base_uom` edit post-ledger → `restrict_violation`).
- **12. Acceptance Criteria:** Discrete fractional writes & post-usage UOM mutations fail deterministically at PostgreSQL level.
- **13. Verification:** `./mvnw test -Dtest=DatabaseV5SchemaIntegrityIntegrationTest`.
- **14. Risks/Rollback:** Ensure trigger checks `FOR SHARE` on `products` only on child inserts/updates to match Tier 4→Tier 5 order (`ADR-003`).

---

## Milestone M2 — Shared Core, Idempotency, Org Settings & RBAC

### `R1A-M2-01` — `NumericQuantityValidator` & Canonical Decimal JSON Configuration
- **1. Task ID / Milestone:** `R1A-M2-01` (`M2`) — **[IMPLEMENTED]**
- **3. Objective:** Create pre-DB quantity validator rejecting >4 fractional digits/excess integers and configure Jackson to serialize canonical plain decimal strings without float drift.
- **4. Current Repo State:** Reused `MonetaryValidator` bounds (`MAX_NUMERIC_19_4`, `MAX_SCALE = 4`, `MAX_INTEGER_DIGITS = 15`); enabled `WRITE_BIGDECIMAL_AS_PLAIN` in `JacksonConfig.java` and `IdempotencyService.createDefaultObjectMapper()`; added `NumericQuantityValidator` + `QuantityPlainStringSerializer` (preserving numeric serialization for existing monetary fields until DTO cutover in `M3`–`M4`).
- **5. Affected Files:** `shared/validation/NumericQuantityValidator.java` (new), `shared/jackson/QuantityPlainStringSerializer.java` (new), `shared/JacksonConfig.java`, `shared/validation/NumericQuantityValidatorTest.java` (new).
- **6. Required Work:** Validate non-null, `integerDigits <= 15`, `stripTrailingZeros().scale() <= 4` (zero silent rounding), and `scale <= 0` when `!allowFractional`; serialize API quantity fields via `.stripTrailingZeros().toPlainString()` (`-0.0 → "0"`) using `QuantityPlainStringSerializer` cleanly in `M3`/`M4` DTOs.
- **7. Dependencies:** `R1A-M1-01`.
- **8. DB Implications:** Prevents PostgreSQL silent rounding on 5th+ fractional digits.
- **9. API/Frontend Implications:** Fixes JS IEEE-754 precision contract across quantity DTOs as `M3`–`M4` migrate remaining `long`/`Long` boundaries.
- **10. Security/Integrity:** Rejects excess decimals/scale bounds pre-DB (`400 InvalidOperationException`).
- **11. Required Tests:** Unit tests (`NumericQuantityValidatorTest`) covering `"12.5000" → "12.5"`, `"0.5"` rejected when discrete, `"10.12345"` rejected `400`, `"999999999999999.9999"` accepted, `"1000000000000000"` rejected.
- **12. Acceptance Criteria:** Validator & Jackson roundtrip pass all boundary tests cleanly.
- **13. Verification:** `./mvnw test -Dtest=NumericQuantityValidatorTest`.
- **14. Risks/Rollback:** Remaining `long`/`Long` quantities in `InventoryService`, `OrderService`, `ReservationService`, `TransferService`, `DashboardService`, and `Discrepancy` mappers are cataloged for `M3`–`M4` cutover (`M2` preserves full backward compatibility).

### `R1A-M2-02` — `OperationOutcome<T>`, Mandatory Idempotency & Purge Worker
- **1. Task ID / Milestone:** `R1A-M2-02` (`M2`) — **[IMPLEMENTED]**
- **3. Objective:** Implement `OperationOutcome<T>` + shared `RetryableTransactionExecutor` without savepoints, enforce mandatory `Idempotency-Key` (`400`), typed canonical SHA-256 hashing, `410` compact tombstones, and scheduled purge.
- **4. Current Repo State:** Added `OperationOutcome<T>`, `RetryableTransactionExecutor` (`REQUIRES_NEW`, 3-attempt deadlock/serialization retry), `IdempotencyCanonicalHasher`, `MissingIdempotencyKeyException`, `IdempotencyExpiredException`, `IdempotencyService.executeOutcome(...)`, `IdempotencyCleanupWorker`, and `GlobalExceptionHandler` `400`/`410` handlers; legacy `executeWithStatus` updated for `state`/`tombstone_expires_at`/`EXPIRED_TOMBSTONE` while retaining optional-key bridge behavior until `M3`/`M4` service & test cutover (`R1A-RISK-02`).
- **5. Affected Files:** `shared/transaction/RetryableTransactionExecutor.java` (new), `shared/idempotency/{OperationOutcome,IdempotencyCanonicalHasher,IdempotencyService,IdempotencyCleanupWorker,MissingIdempotencyKeyException,IdempotencyExpiredException}.java`, `security/handler/GlobalExceptionHandler.java`, `OperationOutcomeIdempotencyIntegrationTest.java` (new), `GlobalExceptionHandlerTest.java`.
- **6. Required Work:** Enforce non-blank `16..128` key (`400 IDEMPOTENCY_KEY_REQUIRED`); compute canonical tree hash (`orgId`, `principalId`, `scope`, `pathParams`, sorted object keys, `null` stripped, array order preserved, `-0.0 → "0"`, plain decimals); support `executeOutcome(...)` committing `(COMPLETED, 2xx/4xx, body, resourceId)` with `rollbackOnly == false`; return `410 IDEMPOTENCY_RECORD_EXPIRED` on `EXPIRED_TOMBSTONE`; `@Profile("!test")` `ContextClosedEvent`-safe purge worker (`7d` replay → `EXPIRED_TOMBSTONE` body prune → `365d` delete in `LIMIT 1000 SKIP LOCKED` batches).
- **7. Dependencies:** `R1A-M1-01`, `R1A-M2-01`.
- **8. DB Implications:** Uses `idempotency_records.{state, resource_id, tombstone_expires_at}`.
- **9. API/Frontend Implications:** Returns deterministic `4xx` payloads identically on retry; `410` includes `{ resourceType, resourceId }`.
- **10. Security/Integrity:** Never leaves stale `IN_PROGRESS` claims after crash/rollback; no savepoint `UnexpectedRollbackException`.
- **11. Required Tests:** `OperationOutcomeIdempotencyIntegrationTest` + `GlobalExceptionHandlerTest` + `IdempotencyIntegrationTest`.
- **12. Acceptance Criteria:** Deterministic rejections commit cleanly with zero domain mutations and replay identically; infra `DataAccessException` rolls back completely.
- **13. Verification:** `./mvnw test -Dtest=*Idempotency*,GlobalExceptionHandlerTest`.
- **14. Risks/Rollback:** Helper `TestIdempotency` and mandatory cutover on existing services complete in `M3`–`M4` (`R1A-RISK-02`).

### `R1A-M2-03` — Organization `defaultCurrency` / `timezone` Settings & Auth Metadata
- **1. Task ID / Milestone:** `R1A-M2-03` (`M2`) — **[IMPLEMENTED]**
- **3. Objective:** Persist and expose organization `default_currency` & `timezone` via `Organization`, `GET/PATCH /api/organizations/current/settings`, and `/api/auth/me`, `/login`, `/refresh`, `/switch-org`.
- **4. Current Repo State:** Extended `Organization.java`, added `OrganizationSettingsService`, `OrganizationSettingsController`, DTOs, extended `OrganizationSummaryDto`, `OrganizationMembershipSummaryDto`, `SwitchOrgResponse`, and `UserContextQueryService` (plus TypeScript `frontend/src/types/auth.ts` fields).
- **5. Affected Files:** `organization/domain/Organization.java`, `organization/service/OrganizationSettingsService.java` (new), `organization/controller/OrganizationSettingsController.java` (new), `organization/dto/{UpdateOrganizationSettingsRequest,OrganizationSettingsResponse}.java` (new), `security/dto/{OrganizationSummaryDto,OrganizationMembershipSummaryDto,SwitchOrgResponse}.java`, `security/service/UserContextQueryService.java`, `OrganizationSettingsIntegrationTest.java` (new).
- **6. Required Work:** Add ISO-4217 3-char currency check (`Currency.getInstance`) + `ZoneId.getAvailableZoneIds()` check on `PATCH /api/organizations/current/settings` (`membership:manage`); write `ORGANIZATION_SETTINGS_UPDATED` audit log; return `defaultCurrency` & `timezone` in auth context DTOs.
- **7. Dependencies:** `R1A-M1-01`.
- **8. DB Implications:** Reads/updates `organizations.{default_currency, timezone}` under `OrganizationRepository.lockOrganization`.
- **9. API/Frontend Implications:** Feeds frontend `Intl.NumberFormat` / `Intl.DateTimeFormat` and new-order currency default (`M4`/`M6`/`M7`).
- **10. Security/Integrity:** Restricted to active org `ADMIN` (`membership:manage`) for `PATCH`, `membership:view` for `GET`.
- **11. Required Tests:** `OrganizationSettingsIntegrationTest` (valid/invalid currency & IANA timezone, audit row, auth context reflection, role & cross-org `403` isolation).
- **12. Acceptance Criteria:** Settings update persists, audits, and reflects immediately in `/auth/me` and `/switch-org`.
- **13. Verification:** `./mvnw test -Dtest=*Organization*Test,OrganizationSettingsIntegrationTest`.
- **14. Risks/Rollback:** Preserve `'USD'` backfill for pre-existing test fixtures (`V5`).

### `R1A-M2-04` — RBAC `audit:view` Remediation, `AuthProvider` Sync, `AuditAction` Expansion & Transactional Register Audit
- **1. Task ID / Milestone:** `R1A-M2-04` (`M2`) — **[IMPLEMENTED]**
- **3. Objective:** Align `RolePermissions.java` (`VIEWER` excluded from `audit:view`), synchronize `frontend/src/context/AuthProvider.tsx` (removing phantom `'organization:manage'` and `VIEWER` `'audit:view'`), add product/warehouse/org audit constants & methods, and fix registration audit swallowing.
- **4. Current Repo State:** Fixed `RolePermissions.java`, `AuthProvider.tsx`, `AuditAction.java`, `AuditEntityType.java`, `AuditLogService.java`, `AuthenticationService.java`; updated `RolePermissionsTest`, `AuditLogApiIntegrationTest`, and `AuthProvider.test.tsx`.
- **5. Affected Files:** `organization/domain/RolePermissions.java`, `audit/domain/{AuditAction,AuditEntityType}.java`, `audit/service/AuditLogService.java`, `security/service/AuthenticationService.java`, `RolePermissionsTest.java`, `AuditLogApiIntegrationTest.java`, `frontend/src/context/AuthProvider.tsx`, `frontend/src/context/__tests__/AuthProvider.test.tsx`.
- **6. Required Work:** Remove `AUDIT_VIEW` from `VIEWER_PERMISSIONS`; update `RolePermissionsTest` & `AuditLogApiIntegrationTest` to expect `VIEWER → 403`; add catalog/org audit methods (`Propagation.REQUIRED`); remove `try/catch` swallowing audit in `AuthenticationService.register`; sync frontend `AuthProvider.tsx`.
- **7. Dependencies:** None (`M2` parallel).
- **8. DB Implications:** Supports standardized catalog/warehouse/org `action`/`entity_type` strings on `audit_logs`.
- **9. API/Frontend Implications:** `/api/audit-logs` strictly rejects `VIEWER` (`403`); frontend fallback matches backend `24` permissions identically.
- **10. Security/Integrity:** Eliminates audit-trail PII/IP exposure to `VIEWER` and ensures atomic admin-creation auditing.
- **11. Required Tests:** Updated `RolePermissionsTest`, `AuditLogApiIntegrationTest`, `AuthenticationIntegrationTest`, and `AuthProvider.test.tsx`.
- **12. Acceptance Criteria:** `ADMIN` & `MANAGER` access `/api/audit-logs`; `OPERATOR` & `VIEWER` receive `403 Forbidden`; frontend never emits `'organization:manage'`.
- **13. Verification:** `./mvnw test -Dtest=RolePermissionsTest,AuditLogApiIntegrationTest,AuthenticationIntegrationTest` and frontend Vitest.
- **14. Risks/Rollback:** Verified no remaining backend/frontend fixtures rely on `VIEWER` accessing `/api/audit-logs`.

---

## Milestone M3 — Catalog & Inventory Integrity Refactor

### `R1A-M3-01` — Race-Safe Product Lifecycle, UOM/Fractional/Reorder & Audit
- **1. Task ID / Milestone:** `R1A-M3-01` (`M3`) — **[IMPLEMENTED]**
- **3. Objective:** Add `baseUom`, `allowFractional`, `reorderThreshold` to `Product` lifecycle, implement `POST /api/products/{id}/activate`, serialize `deactivateProduct` cleanly (`FOR NO KEY UPDATE`), and emit audit logs.
- **4. Current Repo State:** Added `baseUom`, `allowFractional`, and `reorderThreshold` validation to `Product`, `CreateProductRequest`, `UpdateProductRequest`, and `ProductResponse`; exposed `POST /api/products/{productId}/activate`; added `JdbcProductOperations` (`FOR NO KEY UPDATE` row locking, `inventory_balances FOR SHARE` stock check, `PENDING` order check, and 6-table usage history guard); enforced structured HTTP `409 Conflict` (`ResourceConflictException` in `GlobalExceptionHandler`) on stock/pending-order/immutable-UOM conflicts; and wired `AuditLogService.logProductLifecycleEvent` across create/update/activate/deactivate.
- **5. Affected Files:** `product/domain/Product.java`, `product/dto/*`, `product/repository/JdbcProductOperations.java` (new), `product/service/ProductService.java`, `product/controller/ProductController.java`, `shared/exception/ResourceConflictException.java` (new), `security/handler/GlobalExceptionHandler.java`, `audit/service/AuditLogService.java`.
- **6. Required Work:** Expose `POST /api/products/{productId}/activate` (`product:manage`); reject invalid `reorderThreshold` against `allowFractional`; lock `products(id) FOR NO KEY UPDATE` on update/deactivate/activate; enforce immutable `baseUom` & `allowFractional` post-history (`409`); block deactivation with structured `409` (`blockingOrderIds`, `totalOnHand`, `totalReserved`) if `inventory_balances` (`FOR SHARE`) have `on_hand > 0 OR reserved > 0` OR plain MVCC read finds `PENDING` orders referencing product; write `PRODUCT_*` audit logs.
- **7. Dependencies:** `R1A-M1-01`, `R1A-M1-02`, `R1A-M2-01`, `R1A-M2-04`.
- **8. DB Implications:** Respects `Tier 4 (Product FOR NO KEY UPDATE) → Tier 5 (Balances FOR SHARE) → lock-free MVCC Order check`.
- **9. API/Frontend Implications:** Adds `/activate`, expands `ProductResponse` (`baseUom`, `allowFractional`, `reorderThreshold`), actionable `409` JSON payload.
- **10. Security/Integrity:** Serializes cleanly against `InventoryService`, `OrderService`, `ReservationService`, `TransferService` (`FOR SHARE`).
- **11. Required Tests:** Unit + `ProductAndWarehouseIntegrationTest` (activate roundtrip, `on_hand > 0` `409`, `PENDING` order `409`, `FULFILLED` historical order allowed, immutable `baseUom`/`allowFractional` `409`, audit rows verified).
- **12. Acceptance Criteria:** Zero stranded pending orders or stocked SKUs can be deactivated; historical orders remain unaffected.
- **13. Verification:** `./mvnw test -Dtest=ProductServiceTest,ProductAndWarehouseIntegrationTest`.
- **14. Risks/Rollback:** Check existing `ProductAndWarehouseIntegrationTest` fixtures that may deactivate products with stock/orders.

### `R1A-M3-02` — Race-Safe Warehouse Lifecycle, Activation & Audit
- **1. Task ID / Milestone:** `R1A-M3-02` (`M3`) — **[IMPLEMENTED]**
- **3. Objective:** Implement `POST /api/warehouses/{id}/activate`, serialize `deactivateWarehouse` & `updateWarehouse` under `FOR NO KEY UPDATE`, block deactivation on active balances, and audit all mutations.
- **4. Current Repo State:** Exposed `POST /api/warehouses/{warehouseId}/activate`; added `JdbcWarehouseOperations` (`FOR NO KEY UPDATE` lock + `inventory_balances FOR SHARE ORDER BY product_id ASC` summary); enforced structured `409 WAREHOUSE_HAS_ACTIVE_STOCK` (`affectedSkuCount`, `totalOnHand`, `totalReserved`) on deactivation when stock remains; and emitted `WAREHOUSE_*` audit logs via `AuditLogService.logWarehouseLifecycleEvent`.
- **5. Affected Files:** `warehouse/repository/JdbcWarehouseOperations.java` (new), `warehouse/service/WarehouseService.java`, `warehouse/controller/WarehouseController.java`.
- **6. Required Work:** Lock `warehouses(id) FOR NO KEY UPDATE` on update/deactivate/activate; on deactivate lock `inventory_balances WHERE warehouse_id = ? ORDER BY product_id ASC FOR SHARE` rejecting `on_hand > 0 OR reserved > 0` (`409` with affected SKU count & transfer recovery hint); emit `WAREHOUSE_*` audit logs.
- **7. Dependencies:** `R1A-M1-01`, `R1A-M2-04`.
- **8. DB Implications:** Strictly follows `Tier 4 (Warehouse) → Tier 5 (Balances FOR SHARE)`.
- **9. API/Frontend Implications:** Exposes `POST /api/warehouses/{warehouseId}/activate` (`warehouse:manage`).
- **10. Security/Integrity:** Eliminates lost deactivation vs stock receipt/transfer priority races.
- **11. Required Tests:** `WarehouseServiceTest` + `ProductAndWarehouseIntegrationTest` (stocked warehouse `409`, empty historical warehouse allowed, activate roundtrip, priority edit vs reservation lock test).
- **12. Acceptance Criteria:** Warehouses with positive stock cannot be archived; empty warehouses archive & reactivate cleanly with audits.
- **13. Verification:** `./mvnw test -Dtest=WarehouseServiceTest,ProductAndWarehouseIntegrationTest`.
- **14. Risks/Rollback:** Confirm existing integration tests transfer stock out before warehouse deactivation.

### `R1A-M3-03` — Refactor `InventoryService` (`OperationOutcome<T>`, `FOR SHARE` Locks, `BigDecimal`)
- **1. Task ID / Milestone:** `R1A-M3-03` (`M3`) — **[IMPLEMENTED]**
- **3. Objective:** Eliminate pre-TX JPA checks in `InventoryService`, move validation inside single `REQUIRES_NEW` attempts under `Warehouse → Product → Balance` locks, migrate quantities to `BigDecimal`, and adopt `OperationOutcome<T>`.
- **4. Current Repo State:** Removed class-level `@Transactional` on `InventoryService`; wrapped mutations in `RetryableTransactionExecutor` + `IdempotencyService.executeOutcome` enforcing mandatory `16..128`-char `Idempotency-Key`; acquired `Warehouse FOR SHARE → Product FOR SHARE → Balance FOR UPDATE` inside single TX; validated decimals/discrete SKUs via `NumericQuantityValidator`; eliminated orphan `(0,0)` balance row insertion on rejected negative adjustments/duplicate opening balances; converted inventory DTOs/JDBC/audit overloads to `BigDecimal` + `QuantityPlainStringSerializer` (retaining `long` M4 bridge overloads until `M4`); updated `InventoryController` to unwrap `OperationOutcome` and `DemoEnvironmentSeeder` keys to `>= 16` chars.
- **5. Affected Files:** `inventory/dto/{OpeningBalanceRequest,ReceiveStockRequest,AdjustStockRequest,InventoryBalanceResponse,LedgerEntryDto}.java`, `inventory/repository/JdbcInventoryOperations.java`, `inventory/service/InventoryService.java`, `inventory/controller/InventoryController.java`, `audit/service/AuditLogService.java`, `demo/service/DemoEnvironmentSeeder.java`, `testutil/TestIdempotency.java` (new).
- **6. Required Work:** Remove class `@Transactional`; add 3-attempt non-TX retry loop calling `TransactionTemplate(REQUIRES_NEW)` + `IdempotencyService.executeOutcome`; inside Step 2 lock `warehouses(id) FOR SHARE → products(id) FOR SHARE`, check `active`, check `NumericQuantityValidator(allowFractional)` & `OPENING_BALANCE`/non-negative `available`, return `OperationOutcome.rejected(...)` cleanly on failure; only on pass run `ensureBalanceRowExists → lockAndGetBalance → updateBalance → ledger → audit`; update controller to unwrap `OperationOutcome`.
- **7. Dependencies:** `R1A-M1-01`, `R1A-M1-02`, `R1A-M2-01`, `R1A-M2-02`, `R1A-M3-01`, `R1A-M3-02`.
- **8. DB Implications:** Prevents orphan `inventory_balances` creation on rejected/deactivated requests; exact `NUMERIC(19,4)` SQL deltas.
- **9. API/Frontend Implications:** Canonical decimal string responses; `400` if `Idempotency-Key` omitted; deterministic `409` cached on duplicate insufficient-stock retry.
- **10. Security/Integrity:** Closes `receiveStock` vs `deactivateWarehouse`/`deactivateProduct` concurrency race (`ADR-003`).
- **11. Required Tests:** Update existing Inventory integration tests + add `CountDownLatch` `receiveStock` vs `deactivateWarehouse`/`deactivateProduct` & fractional `12.5 KG` / discrete rejection `0.5 PCS` tests.
- **12. Acceptance Criteria:** Zero check-then-act deactivation races; cached `409` retries write 0 ledger/balance rows.
- **13. Verification:** `./mvnw test -Dtest=*Inventory*Test,*Idempotency*Test`.
- **14. Risks/Rollback:** Preserve `OPENING_BALANCE` historical existence check inside TX under `Balance FOR UPDATE`.

### `R1A-M3-04` — Mandatory Idempotency & `BigDecimal` on Reconciliation Trigger & Discrepancies
- **1. Task ID / Milestone:** `R1A-M3-04` (`M3`) — **[IMPLEMENTED]**
- **3. Objective:** Make `POST /api/inventory/reconciliation/trigger` idempotent with `Idempotency-Key` and convert reconciliation discrepancies/queries to `BigDecimal`.
- **4. Current Repo State:** Updated `DiscrepancyController.triggerReconciliation()` to require `Idempotency-Key` via `RetryableTransactionExecutor` + `IdempotencyService.executeOutcome` (running `InventoryReconciliationService.reconcile` in `Propagation.REQUIRES_NEW` `Isolation.REPEATABLE_READ` followed by `syncDiscrepancies` inside the outer idempotent write TX); converted `ReconciliationDiscrepancy`, `DiscrepancyResponse`, `JdbcInventoryOperations.reconcile`, and `JdbcDiscrepancyOperations` to `BigDecimal` + plain-string serialization.
- **5. Affected Files:** `inventory/controller/DiscrepancyController.java`, `inventory/service/InventoryReconciliationService.java`, `inventory/dto/{ReconciliationDiscrepancy,DiscrepancyResponse}.java`, `inventory/repository/{JdbcInventoryOperations,JdbcDiscrepancyOperations}.java`.
- **6. Required Work:** Wrap `POST /api/inventory/reconciliation/trigger` in single-attempt `IdempotencyService.executeOutcome` (requiring `Idempotency-Key`, replaying stored `ReconciliationReportResponse` without double-incrementing `consecutive_detection_count` — note `ScheduledReconciliationWorker` continues using advisory lock); convert `SUM(on_hand_delta)` / `observed_*` mappers to `BigDecimal`.
- **7. Dependencies:** `R1A-M2-01`, `R1A-M2-02`, `R1A-M3-03`.
- **8. DB Implications:** `NUMERIC(19,4)` parity queries (`SUM(ledger) == balance`).
- **9. API/Frontend Implications:** `triggerReconciliation` requires `Idempotency-Key`; discrepancy DTO values become canonical decimal strings.
- **10. Security/Integrity:** Retains existing optimistic `version` check on `PATCH /discrepancies/{id}` + `REPEATABLE READ` snapshot in `reconcile()`.
- **11. Required Tests:** Duplicate `POST /trigger` with same `Idempotency-Key` leaves `consecutive_detection_count == 1`; fractional mismatch `0.25` reconciliation detection test.
- **12. Acceptance Criteria:** `consecutive_detection_count` never inflates on retried POSTs; decimal ledger drift detected accurately.
- **13. Verification:** `./mvnw test -Dtest=*Discrepancy*Test,*Reconciliation*Test`.
- **14. Risks/Rollback:** Check `ScheduledReconciliationWorkerIntegrationTest` for advisory lock behavior preservation.

---

## Milestone M4 — Transfers, Orders, Reservations, Workers & Dashboard

### `R1A-M4-01` — Refactor `TransferService` & DTOs (`BigDecimal` + `OperationOutcome<T>`)
- **1. Task ID / Milestone:** `R1A-M4-01` (`M4`) — **[IMPLEMENTED]**
- **3. Objective:** Convert `TransferService` and transfer DTOs to `BigDecimal`, pure JDBC validation (`Warehouses ASC FOR SHARE → Products ASC FOR SHARE → check discrete/active`), and `OperationOutcome<T>`.
- **4. Current Repo State:** Converted `TransferItemRequest`, `TransferItemResponse`, and `JdbcInventoryOperations` transfer/ledger paths to `BigDecimal` + `QuantityPlainStringSerializer`; refactored `TransferService` (`transferStockOutcome` + `RetryableTransactionExecutor` + `IdempotencyService.executeOutcome`, canonical `Warehouses ASC FOR SHARE → Products ASC FOR SHARE → Balances FOR UPDATE`, `NumericQuantityValidator`, zero-orphan-row `INSUFFICIENT_STOCK` check, `BigDecimal` conservation verification); updated `TransferController` to unwrap `OperationOutcome<T>`.
- **5. Affected Files:** `transfer/dto/{TransferItemRequest,TransferItemResponse,TransferResponse}.java`, `transfer/service/TransferService.java`, `transfer/controller/TransferController.java`, `JdbcInventoryOperations.java`.
- **6. Required Work:** Move active/domain validation cleanly into Step 2 JDBC `FOR SHARE` checks (keep only pure null/distinct-warehouse syntactic checks outside TX); enforce `allowFractional` on `item.quantity`; convert `available = onHand.subtract(reserved)` checks & `OUT`/`IN` ledger entries to `BigDecimal`; unwrap `OperationOutcome<T>` in `TransferController`.
- **7. Dependencies:** `R1A-M2-01`, `R1A-M2-02`, `R1A-M3-03`.
- **8. DB Implications:** Exact `NUMERIC(19,4)` zero-sum `OUT`/`IN` ledger pairs.
- **9. API/Frontend Implications:** Mandatory `Idempotency-Key` (`400` if absent); cached `409` on duplicate insufficient-stock transfer.
- **10. Security/Integrity:** Preserves canonical `Warehouses ASC → Products ASC → Balances(prod ASC, wh ASC)` locks.
- **11. Required Tests:** Update `Transfer*Test.java` + fractional `3.5 M` transfer & deterministic `409` idempotent replay test.
- **12. Acceptance Criteria:** Zero balance drift across bidirectional transfers; zero Hibernate writes on rejected outcomes.
- **13. Verification:** `./mvnw test -Dtest=*Transfer*Test`.
- **14. Risks/Rollback:** Ensure `listTransfers` / `getTransfer` SQL mappers read `BigDecimal` consistently.

### `R1A-M4-02` — Refactor `OrderService`, Retire Active `FULFILLING`, Add `uomSnapshot` & `defaultCurrency`
- **1. Task ID / Milestone:** `R1A-M4-02` (`M4`) — **[IMPLEMENTED]**
- **3. Objective:** Update `OrderService` to `BigDecimal`, capture `uom_snapshot`, default `currency` to `organization.default_currency`, handle `external_order_reference` uniqueness cleanly, use `OperationOutcome<T>`, and retire `FULFILLING` from active lifecycle.
- **4. Current Repo State:** Deprecated `OrderStatus.FULFILLING` and rejected `status=FULFILLING` filtering; added `uomSnapshot` to `OrderItem`/`OrderItemResponse`; converted `OrderItemRequest`/`OrderItemResponse`/`JdbcOrderOperations` to `BigDecimal` + `QuantityPlainStringSerializer`; refactored `OrderService` (`createOrderOutcome`, `confirmOrderOutcome`, `cancelOrderOutcome`, `fulfillOrderOutcome`) to `RetryableTransactionExecutor` + `IdempotencyService.executeOutcome`, org `default_currency` fallback, `uq_orders_external_ref_active` conflict handling (`ON CONFLICT DO NOTHING RETURNING id` + `409 DUPLICATE_EXTERNAL_ORDER_REFERENCE`), and pure JDBC `findOrderSummary`/`lockActiveReservationForOrder`; updated `OrderController` to return `OperationOutcome<T>`.
- **5. Affected Files:** `order/domain/{OrderItem,OrderStatus}.java`, `order/dto/{OrderItemRequest,OrderItemResponse,OrderResponse}.java`, `order/repository/JdbcOrderOperations.java`, `order/service/OrderService.java`, `order/controller/OrderController.java`.
- **6. Required Work:** Add `uomSnapshot` (`OrderItem` & DTOs); fallback `currency` to `organization.default_currency` when null/blank; lock `products ASC FOR SHARE` checking active + `allowFractional`; handle `uq_orders_external_ref_active` via pre-check/`ON CONFLICT DO NOTHING` returning deterministic `OperationOutcome.rejected(409, DUPLICATE_EXTERNAL_ORDER_REFERENCE)` cleanly without TX abort; use pure JDBC reads inside `confirmOrder`/`cancelOrder`/`fulfillOrder` (`Order FOR UPDATE → Reservation(ACTIVE) FOR UPDATE → Balances(prod ASC, wh ASC) FOR UPDATE`), returning `OperationOutcome<T>`; keep `OrderStatus.FULFILLING` deprecated/unreachable (or reject filter/transition in active API).
- **7. Dependencies:** `R1A-M1-01`, `R1A-M2-01`, `R1A-M2-02`, `R1A-M2-03`, `R1A-M3-01`.
- **8. DB Implications:** `uq_orders_external_ref_active` allows cancelled external reference reuse; `order_items.uom_snapshot` frozen.
- **9. API/Frontend Implications:** Canonical 5 active statuses; deterministic `409` caching on confirm/cancel/fulfill/duplicate ref.
- **10. Security/Integrity:** No JPA dirty state flush possible during `OperationOutcome` rejections.
- **11. Required Tests:** `Order*Test.java` + cancelled external ref reuse test + fractional order line test + org `INR` default currency test.
- **12. Acceptance Criteria:** `createOrder`/`confirm`/`cancel`/`fulfill` commit deterministically and replay `201`/`200`/`409` accurately.
- **13. Verification:** `./mvnw test -Dtest=*Order*Test`.
- **14. Risks/Rollback:** Check existing `Orders` tests if any mock `FULFILLING` or rely on `'USD'` default when org uses `'USD'` backfill.

### `R1A-M4-03` — Update `ReservationService`, Partial Index Support & Manual `releaseReservation`
- **1. Task ID / Milestone:** `R1A-M4-03` (`M4`) — **[IMPLEMENTED]**
- **3. Objective:** Migrate `ReservationService` to `BigDecimal` & `OperationOutcome<T>`, switch queries to `ACTIVE` partial unique index (allowing re-reserve after release), and implement `POST /api/reservations/{reservationId}/release` (+ `/api/orders/{orderId}/release`).
- **4. Current Repo State:** Updated `ReservationRepository.findByOrganizationIdAndOrderId` (`ACTIVE`-first native query) and `JdbcReservationOperations` (`lockActiveReservationForOrder`, `lockReservationById`, `findOrderIdByReservationId`, `findOrderItemsForReservation`, `findReservationSummary`, `BigDecimal` ledger/allocation ops); converted `ReservationAllocationResponse` to `BigDecimal`; refactored `ReservationService` to `RetryableTransactionExecutor` + `IdempotencyService.executeOutcome` + `BigDecimal.min` allocation splitting and added `releaseReservationOutcome`/`releaseReservationForOrderOutcome` (`Order FOR UPDATE -> Reservation FOR UPDATE -> Balances FOR UPDATE`); exposed `POST /api/reservations/{id}/release` & `POST /api/orders/{orderId}/release` (`@PreAuthorize("hasAuthority('reservation:release')")`).
- **5. Affected Files:** `reservation/domain/ReservationAllocation.java`, `reservation/dto/*`, `reservation/repository/{ReservationRepository,JdbcReservationOperations}.java`, `reservation/service/ReservationService.java`, `reservation/controller/ReservationController.java`.
- **6. Required Work:** Update repo lookup for active vs latest reservation per order; refactor `createReservation` allocation (`BigDecimal.min`) using pure JDBC `Order FOR UPDATE → Reservation(ACTIVE) FOR UPDATE → Warehouses ASC FOR SHARE → Products ASC FOR SHARE → Balances FOR UPDATE`, returning `OperationOutcome<T>`; implement `releaseReservation` (`reservation:release`, `Idempotency-Key` mandatory, locks `Order FOR UPDATE → Reservation(ACTIVE) FOR UPDATE → Balances FOR UPDATE`, rejects if `order.status != PENDING` cleanly via `OperationOutcome`, decrements `reserved`, writes `RELEASE` ledger + `RESERVATION_RELEASED` audit, marks reservation `RELEASED` while leaving `order = PENDING`).
- **7. Dependencies:** `R1A-M1-01`, `R1A-M4-02`.
- **8. DB Implications:** Exercises `uq_reservations_active_per_order` partial unique index cleanly.
- **9. API/Frontend Implications:** Activates dormant `reservation:release` authority; supports multi-cycle `reserve → release → re-reserve`.
- **10. Security/Integrity:** Forbids releasing reservations on `CONFIRMED` orders (`409`); preserves historical allocation rows.
- **11. Required Tests:** `Reservation*Test.java` + `reserve → release → re-reserve` test + reject release on `CONFIRMED` order test + fractional split allocation (`12.5 KG` split across two warehouses) test.
- **12. Acceptance Criteria:** Released reservations return stock to `available`, allow subsequent re-reservation on `PENDING` order, and cache deterministic `409`s.
- **13. Verification:** `./mvnw test -Dtest=*Reservation*Test`.
- **14. Risks/Rollback:** Ensure `GET /api/orders/{orderId}/reservation` picks active or most recent reservation deterministically (`ORDER BY created_at DESC LIMIT 1`).

### `R1A-M4-04` — Harden `ReservationExpirationWorker` & `ReservationExpirationService`
- **1. Task ID / Milestone:** `R1A-M4-04` (`M4`) — **[IMPLEMENTED]**
- **3. Objective:** Guard `ReservationExpirationWorker` with `@Profile("!test")` & `ContextClosedEvent` graceful shutdown, eliminate redundant `lockOrder`, and convert `ReservationExpirationService` to `BigDecimal`.
- **4. Current Repo State:** Added `@Profile("!test")` and `ApplicationListener<ContextClosedEvent>` (`AtomicBoolean isShuttingDown`) to `ReservationExpirationWorker` and `ReservationExpirationService`; removed redundant `lockOrder` in `executeExpirationUnderLocks` (relies on `FOR UPDATE OF o SKIP LOCKED` / `FOR UPDATE OF o`); migrated reservation expiration release deltas to `BigDecimal`.
- **5. Affected Files:** `reservation/worker/ReservationExpirationWorker.java`, `reservation/service/ReservationExpirationService.java`, `JdbcReservationOperations.java`.
- **6. Required Work:** Add `@Profile("!test")` and `AtomicBoolean isShuttingDown` (`ContextClosedEvent` listener) matching `ScheduledReconciliationWorker`; remove duplicate `lockOrder` in `executeExpirationUnderLocks` (use `Order` status from `findNextExpiredCandidate`/`findExpiredCandidateForOrder` `FOR UPDATE OF o`); migrate release deltas to `BigDecimal`.
- **7. Dependencies:** `R1A-M4-03`.
- **8. DB Implications:** Clean `Order(SKIP LOCKED) → Reservation(FOR UPDATE) → Balances(FOR UPDATE)` chain.
- **9. API/Frontend Implications:** Deterministic expiration in production; zero flaky background noise in `@SpringBootTest(profile="test")`.
- **10. Security/Integrity:** Ensures shutdown interrupts loops safely without corrupting batches.
- **11. Required Tests:** Update `ReservationExpiration*Test.java` + unit shutdown flag test.
- **12. Acceptance Criteria:** Worker skips sweep when `isShuttingDown == true`; fractional expiration releases exact decimal `reserved_delta`.
- **13. Verification:** `./mvnw test -Dtest=ReservationExpiration*Test`.
- **14. Risks/Rollback:** Check `ReservationExpirationConfigurationTest` expectations when `!test` profile is enabled/disabled.

### `R1A-M4-05` — Update `DashboardService`, `JdbcDashboardOperations` & `DemoEnvironmentSeeder`
- **1. Task ID / Milestone:** `R1A-M4-05` (`M4`) — **[IMPLEMENTED]**
- **3. Objective:** Migrate dashboard quantity aggregates to `BigDecimal`, add `expiredCount` to `OrderPipelineSummary`, and update `DemoEnvironmentSeeder` for decimal quantities & a fractional sample SKU (`R1A-DEC-01`).
- **4. Current Repo State:** Converted `DashboardSummaryResponse` & `WarehouseDashboardResponse` stock aggregates to `BigDecimal` + `QuantityPlainStringSerializer` and added `expiredCount` to `OrderPipelineSummary`; updated `JdbcDashboardOperations` & `DashboardService` to normalize `BigDecimal` aggregates and populate `EXPIRED` order count; updated `DemoEnvironmentSeeder` with `>= 16`-char `Idempotency-Key` values and fractional `KG` SKU (`SKU-MAINT-005`, `allowFractional=true`, decimal stock, expired order & transfer lines).
- **5. Affected Files:** `dashboard/dto/{DashboardSummaryResponse,WarehouseDashboardResponse}.java`, `dashboard/repository/JdbcDashboardOperations.java`, `dashboard/service/DashboardService.java`, `demo/service/DemoEnvironmentSeeder.java`.
- **6. Required Work:** Convert stock aggregate fields to `BigDecimal`; include `EXPIRED` query count in `OrderPipelineSummary` (removing any `FULFILLING` expectation); update demo seeder to supply `Idempotency-Key` & include >=1 fractional SKU (`KG`, `allowFractional=true`, e.g., `12.5 KG` stock) if `R1A-DEC-01` approved.
- **7. Dependencies:** `R1A-M4-01`, `R1A-M4-02`, `R1A-M4-03`.
- **8. DB Implications:** Reads `NUMERIC(19,4)` sums cleanly.
- **9. API/Frontend Implications:** Dashboard summary JSON exposes canonical decimal strings & `expiredCount`.
- **10. Security/Integrity:** Read-only `REPEATABLE READ` isolation preserved in `DashboardService`.
- **11. Required Tests:** `DashboardApiIntegrationTest`, `DemoSeederIntegrationTest`, `DemoSeederIdempotencyTest`.
- **12. Acceptance Criteria:** Dashboard displays accurate fractional stock sums & non-zero `expiredCount` when orders expire; demo seeds idempotently.
- **13. Verification:** `./mvnw test -Dtest=DashboardApiIntegrationTest,Demo*Test`.
- **14. Risks/Rollback:** Verify `DemoSeederProductionRejectionTest` remains green.

---

## Milestone M5 — Full Backend Testcontainers Verification Gate

### `R1A-M5-01` — Real PostgreSQL 16 Transaction, Concurrency & Parity Verification Suite
- **1. Task ID / Milestone:** `R1A-M5-01` (`M5`) — **[IMPLEMENTED]**
- **3. Objective:** Build comprehensive PostgreSQL 16 Testcontainers integration tests proving all R1A concurrency, `OperationOutcome<T>`, decimal, deactivation, and ledger invariants.
- **4. Current Repo State:** Full PostgreSQL 16 Testcontainers suite executed cleanly (`557/557` passing in M5 run against real PostgreSQL 16 containers via Flyway `V1`–`V5.1`); background-worker test-profile & lifecycle hardening completed cleanly alongside M6 (`c736cf773da758b656ee67d06f84e147909fd803`).
- **5. Affected Files:** New/updated integration test classes under `backend/src/test/java/com/stockguard/{shared/idempotency,inventory,product,warehouse,order,reservation}/`.
- **6. Required Work:** Implement real-PostgreSQL tests specified in [R1A_VERIFICATION_MATRIX.md](R1A_VERIFICATION_MATRIX.md) (atomic `409` caching with zero Hibernate flush & zero `UnexpectedRollbackException`, `40P01` rollback & fresh `REQUIRES_NEW` retry, `410` tombstone expiry, `CountDownLatch` `receiveStock` vs `deactivateWarehouse`/`deactivateProduct`, `createOrder` vs `deactivateProduct`, fractional/discrete precision & DB trigger rejections, full ledger-to-balance parity sweep).
- **7. Dependencies:** All `M1`–`M4` tasks complete.
- **8. DB Implications:** Runs against Testcontainers PostgreSQL 16 (`test` profile).
- **9. API/Frontend Implications:** Locks backend R1A contract cleanly before final frontend sign-off.
- **10. Security/Integrity:** Verifies cross-org `403` isolation on new org settings/activate/release endpoints.
- **11. Required Tests:** `./mvnw clean verify -B` full unit + integration gate.
- **12. Acceptance Criteria:** Zero failures/errors/skips across existing (`70` classes) + new R1A integration tests.
- **13. Verification:** `./mvnw clean verify -B` (with Testcontainers Docker daemon available).
- **14. Risks/Rollback:** Test execution timing fluctuations avoided by `@Profile("!test")` on background workers and explicit `CountDownLatch` synchronization.

---

## Milestone M6 — Frontend Contracts, Auth Context & Formatters

### `R1A-M6-01` — Update TS Domain Types, Decimal Formatters & Org Timezone/Currency Helpers
- **1. Task ID / Milestone:** `R1A-M6-01` (`M6`) — **[IMPLEMENTED]**
- **3. Objective:** Switch frontend TypeScript quantity types to decimal strings (`string`), remove `FULFILLING`, add `expiredCount`, add UOM/org settings types, and implement safe `Intl` currency/timezone/decimal utilities.
- **4. Current Repo State:** Converted TS domain types to canonical decimal strings (`QuantityPlainStringSerializer` parity), removed retired `FULFILLING`, added `expiredCount`, UOM/fractional/reorder fields, org currency/timezone types, and implemented `BigInt` fixed-point `NUMERIC(19,4)` formatters/validators in `frontend/src/utils/formatters.ts` (completed in M6 commit `c736cf773da758b656ee67d06f84e147909fd803`).
- **5. Affected Files:** `frontend/src/types/{inventory,order,transfer,dashboard,product,auth,organization}.ts`, `frontend/src/utils/formatters.ts` (new).
- **6. Required Work:** Type quantities strictly as `string` (plain decimal); update `OrderStatus` to canonical 5 states; add `defaultCurrency`/`timezone` to auth org summaries; create deterministic decimal display & `Intl.NumberFormat`/`Intl.DateTimeFormat` timezone formatters.
- **7. Dependencies:** `M2`–`M4` API contracts finalized.
- **8. DB Implications:** None.
- **9. API/Frontend Implications:** Matches backend canonical decimal-string API JSON identically.
- **10. Security/Integrity:** Formatting only; validates decimals client-side prior to request submission.
- **11. Required Tests:** Unit Vitest tests for `formatQuantity`, `formatCurrency`, `formatOrgTimestamp` across `'Asia/Kolkata'`, `'UTC'`, `'INR'`, `'USD'`.
- **12. Acceptance Criteria:** `tsc --noEmit` & Vitest formatter tests pass cleanly.
- **13. Verification:** `cd frontend; npx tsc --noEmit; npm test`.
- **14. Risks/Rollback:** Breaks old page components temporarily until `M7` updates consumers cleanly (`tsc` guides all touchpoints).

### `R1A-M6-02` — API Client `Idempotency-Key` Integration, Activation/Release Endpoints & `409`/`410` Recovery Parsing
- **1. Task ID / Milestone:** `R1A-M6-02` (`M6`) — **[IMPLEMENTED]**
- **3. Objective:** Ensure every required mutating API helper attaches a caller/form-scoped UUIDv4 `Idempotency-Key`, expose new R1A endpoints (`/activate`, `/release`, `/settings`), and parse structured `409`/`410` error metadata.
- **4. Current Repo State:** Added `createIdempotencyKey()`, attached `Idempotency-Key` on inventory/transfer/order/reservation/reconciliation mutations, added `/activate`, `/release`, `/settings` helpers, and added typed `ApiError.payload` `409`/`410` parsing (`c736cf773da758b656ee67d06f84e147909fd803`); M7 fixed `updateOrganizationSettingsApi` HTTP method from `PUT` to `PATCH` with live MockMvc/Testcontainers verification.
- **5. Affected Files:** `frontend/src/api/{client,inventory,orders,transfers,reservations,products,warehouses,organizations,reconciliation}.ts`.
- **6. Required Work:** Add `createIdempotencyKey()` helper (`crypto.randomUUID()` fallback); require/accept `idempotencyKey` on inventory/transfer/order/reservation/reconciliation-trigger calls; add `activateProductApi`, `activateWarehouseApi`, `releaseReservationApi`, `updateOrganizationSettingsApi`; expose typed `ApiError.payload` parsing for `409` blocking entities & `410` `resourceId`.
- **7. Dependencies:** `R1A-M6-01`.
- **8. DB Implications:** None.
- **9. API/Frontend Implications:** 1:1 coverage of all R1A backend endpoints.
- **10. Security/Integrity:** Preserves `X-StockGuard-CSRF: 1` & in-memory JWT + cookie refresh flow cleanly.
- **11. Required Tests:** Expand `frontend/src/api/__tests__/client.test.ts` validating `Idempotency-Key` header propagation and `409`/`410` `ApiError` parsing.
- **12. Acceptance Criteria:** Zero mutating required POSTs omit `Idempotency-Key`.
- **13. Verification:** `cd frontend; npm test -- src/api/__tests__/client.test.ts`.
- **14. Risks/Rollback:** None.

### `R1A-M6-03` — Sync `AuthProvider`, Remove Phantom `'organization:manage'` & Align `VIEWER` `audit:view`
- **1. Task ID / Milestone:** `R1A-M6-03` (`M6`) — **[IMPLEMENTED]**
- **3. Objective:** Remove phantom `'organization:manage'` (`AuthProvider.tsx:250`), remove `'audit:view'` from `VIEWER` (`L290`), store org `defaultCurrency`/`timezone` in auth context, and ensure live `/switch-org` server authorities drive `Sidebar` & guards.
- **4. Current Repo State:** Removed phantom `'organization:manage'` and `VIEWER` `'audit:view'`, stored org localization metadata & dynamic authority sync in `AuthProvider`, and gated `Sidebar` navigation strictly by permissions (`c736cf773da758b656ee67d06f84e147909fd803`).
- **5. Affected Files:** `frontend/src/context/{AuthContext,AuthProvider}.tsx`, `frontend/src/components/layout/Sidebar.tsx`, `frontend/src/context/__tests__/AuthProvider.test.tsx`.
- **6. Required Work:** Align fallback map strictly with 24 backend `Permission` authorities (excluding `audit:view` from `VIEWER`), store active `defaultCurrency`/`timezone` on active org state, expose clean helper `hasPermission(...)`.
- **7. Dependencies:** `R1A-M2-03`, `R1A-M2-04`, `R1A-M6-01`.
- **8. DB Implications:** None.
- **9. API/Frontend Implications:** UI navigation hides `Audit Logs` for `VIEWER`, shows `Org Settings` for `ADMIN`.
- **10. Security/Integrity:** Prevents misleading client-side UI buttons that backend rejects `403`.
- **11. Required Tests:** Update `AuthProvider.test.tsx` & `AppShell.test.tsx`.
- **12. Acceptance Criteria:** Client permission set matches Java `RolePermissions` identically for all 4 roles.
- **13. Verification:** `cd frontend; npm test -- src/context/__tests__/AuthProvider.test.tsx`.
- **14. Risks/Rollback:** Remember UI guards remain strictly presentational.

---

## Milestone M7 — Frontend Operational Workflows & Tests

### `R1A-M7-01` — Upgrade Catalog Pages (`ProductsPage`, `WarehousesPage`)
- **1. Task ID / Milestone:** `R1A-M7-01` (`M7`) — **[IMPLEMENTED]**
- **3. Objective:** Add UOM/fractional/reorder fields, SKU/warehouse reactivation toggles, and structured `409` deactivation conflict recovery modals linking cleanly to blocking orders or stock transfers.
- **4. Current Repo State:** Added batch-computed `hasUsageHistory` on backend `ProductResponse` (via `JdbcProductOperations.findProductIdsWithUsageHistory` without N+1 queries) and MockMvc `ProductAndWarehouseIntegrationTest` contract coverage; updated `ProductsPage` to default `UNIT` across backend's 11 allowed UOMs, proactively lock `baseUom` and `allowFractional` in Edit modal when `hasUsageHistory` is true (preserving `409 PRODUCT_UOM_IMMUTABLE` defense-in-depth), and keep `WarehousesPage` / `ProductsPage` activation toggles and `409` recovery modals covered in `ProductsPage.test.tsx` & `WarehousesPage.test.tsx`.
- **5. Affected Files:** `frontend/src/pages/app/{ProductsPage,WarehousesPage}.tsx`, `frontend/src/pages/app/__tests__/ProductsPage.test.tsx`.
- **6. Required Work:** Add `baseUom` select + `allowFractional` toggle (disabled/read-only with helper note once product has transactions/stock/orders) + `reorderThreshold` decimal input; add `Activate` button on inactive rows; intercept `409` blocking dependency responses in an actionable recovery modal linking directly to `/app/orders` or `/app/transfers`.
- **7. Dependencies:** `R1A-M6-02`, `R1A-M6-03`, `R1A-M3-01`, `R1A-M3-02`.
- **8. DB Implications:** None.
- **9. API/Frontend Implications:** Uses updated `/api/products*` & `/api/warehouses*` endpoints.
- **10. Security/Integrity:** Checks `product:manage` / `warehouse:manage` for action triggers.
- **11. Required Tests:** Expand `ProductsPage.test.tsx` + warehouse activation & `409` recovery modal tests.
- **12. Acceptance Criteria:** Inactive catalog items reactivate smoothly; blocked archives guide operator recovery cleanly.
- **13. Verification:** `cd frontend; npm test`.
- **14. Risks/Rollback:** None.

### `R1A-M7-02` — Upgrade Operational Workflows (`Dashboard`, `Inventory`, `Orders`, `Reservations`, `Transfers`, `Reconciliation`, `Audit`, `OrgSettings`)
- **1. Task ID / Milestone:** `R1A-M7-02` (`M7`) — **[IMPLEMENTED]**
- **3. Objective:** Complete decimal string/UOM rendering, per-submission persistent `Idempotency-Key` retries, manual reservation release + re-reserve UI, `FULFILLING` removal, `EXPIRED` KPI, org timezone/currency rendering, and Org Settings UI.
- **4. Current Repo State:** Aligned `updateOrganizationSettingsApi` to `PATCH` + added `HttpRequestMethodNotSupportedException` `405` mapping in `GlobalExceptionHandler`; implemented canonical payload-bound `Idempotency-Key` reuse/rotation and shared `IdempotencyExpiredBanner` `410` recovery across `InventoryPage`, `OrdersPage`, `ReservationsPage`, `TransfersPage`, and `ReconciliationPage`; added decimal string `unitPrice` & live `BigInt` subtotal/total in `OrdersPage`; enriched `ReservationsPage` allocations with SKU/facility/UOM lookup; excluded inactive SKUs/warehouses from action selectors while preserving historical display labels; aligned `ResolutionSource` (`SYSTEM`/`HUMAN`); added `<RequirePermission>` route guards in `App.tsx`, tenant `<Outlet key={currentOrg?.id}>` remounting in `AppShell.tsx`, and ARIA dialog semantics in `Modal.tsx`.
- **5. Affected Files:** `frontend/src/pages/app/{DashboardPage,InventoryPage,OrdersPage,ReservationsPage,TransfersPage,ReconciliationPage,AuditLogsPage}.tsx`, `OrgSettingsPanel` / `TeamPage.tsx` (or `/app/settings` route in `App.tsx`), `Sidebar.tsx`.
- **6. Required Work:** Wire submission-level `idempotencyKey` state (reset on form edit/modal reopen, reused across retries); display `baseUom` & decimal validation (`0.0001` vs integer); default order currency to `org.defaultCurrency`; format amounts & timestamps via `M6-01` helpers; remove `FULFILLING` badge/filter; add **Release Reservation** (`reservation:release`) & **Re-Reserve** actions; add `EXPIRED` pipeline card on `DashboardPage`; handle `410` expired tombstone recovery links cleanly; add Org Settings editor (`membership:manage`).
- **7. Dependencies:** `R1A-M6-01`, `R1A-M6-02`, `R1A-M6-03`, `M4`.
- **8. DB Implications:** None.
- **9. API/Frontend Implications:** Full parity with R1A backend & OpenAPI contracts.
- **10. Security/Integrity:** Preserves accessibility (`:focus-visible`, keyboard nav, Mineral & Signal palette, `prefers-reduced-motion`).
- **11. Required Tests:** Update `DashboardPage.test.tsx`, `OrdersPage.test.tsx`, `TransfersPage.test.tsx`, `AuditLogsPage.test.tsx`, `TeamPage.test.tsx` + add Reservation release & `InventoryPage` decimal tests.
- **12. Acceptance Criteria:** Every workflow handles loading/empty/error/409/410 recovery cleanly with org-localized formatting.
- **13. Verification:** `cd frontend; npx oxlint; npm test; npm run build`.
- **14. Risks/Rollback:** Coordinate `OrdersPage.test.tsx` `FULFILLING` test removal cleanly (`OrdersPage.test.tsx:120-168`).

### `R1A-M7-03` — Full Frontend Build, Type-Check & Regression Suite Sign-off
- **1. Task ID / Milestone:** `R1A-M7-03` (`M7`) — **[IMPLEMENTED]**
- **3. Objective:** Verify zero TypeScript, `oxlint`, Vitest, or Vite bundle errors across the updated frontend codebase.
- **4. Current Repo State:** `npx tsc -b` passed (`0` errors), `oxlint` passed (`0` warnings, `0` errors across `107` files), Vitest passed (`20` files, `78` tests), and `vite build` completed in `2.05s` keeping `vendor-three` (`537.90 kB`) isolated to `MarketingPage` & `WarehouseVisualizer` chunks outside `/app`.
- **5. Affected Files:** `frontend/src/**/*`.
- **6. Required Work:** Run full static & test checks; ensure bundle chunks (`vendor-three`, `vendor-react`, `vendor-lucide`) build cleanly without pulling `Three.js` into `/app`.
- **7. Dependencies:** `R1A-M7-01`, `R1A-M7-02`.
- **8. DB/9. API/10. Security:** End-to-end client verification.
- **11. Required Tests:** Full Vitest + `tsc` + `oxlint` + `vite build`.
- **12. Acceptance Criteria:** 0 TS errors, 0 `oxlint` warnings/errors, 100% Vitest tests passing, clean production bundle.
- **13. Verification:** `cd frontend; npx tsc --noEmit; npx oxlint; npm test; npm run build`.
- **14. Risks/Rollback:** None.

---

## Milestone M8 — Contract Sync, Observability & Release Gate

### `R1A-M8-01` — OpenAPI Sync, Prometheus Alert Alignment & Full R1A Release Gate
- **1. Task ID / Milestone:** `R1A-M8-01` (`M8`)
- **3. Objective:** Update `docs/api/openapi.yaml` to match all R1A routes/decimal strings/`Idempotency-Key` rules, align `prometheus/alerts.yml` & `monitoring-and-alerting.md` with `StockGuardMetrics`, refresh M13+ Playwright acceptance scripts, and pass full stack release checks.
- **4. Current Repo State:** M8-A OpenAPI 3.1 synchronization is committed (`33a235ae`). M8-B/C (Prometheus `alerts.yml` & `monitoring-and-alerting.md` alignment, Alertmanager `url_file` routing/inhibition, Nginx headers/`404` blocking, and isolated `stockguard-staging` verification) is committed (`bc705871`). M8-D (disposable `docker-compose.e2e.yml` stack + `10`-test Playwright acceptance suite across `frontend/e2e/01..06`) is committed (`d0bd5300`). M8-E (hardened `backup-db.*`/`restore-db.*` with mandatory `.sha256` sidecars, stream validation, `--single-transaction` restore, ADR-002 dual-role ownership & DML-only grants, `docker inspect` anti-bypass `-DrTest` guard, and `scripts/verify-dr.ps1` + WSL2 Ubuntu Linux Bash roundtrip & failure-path checks) is implemented and verified (`33.20s` core recovery / `40.70s` end-to-end local telemetry, `0` discrepancies). Final full release gate remains pending.
- **5. Affected Files:** `docs/api/openapi.yaml`, `docs/api/README.md`, `backend/pom.xml`, `backend/Dockerfile`, `backend/src/main/resources/application.yml`, `prometheus/alerts.yml`, `prometheus/prometheus.yml`, `prometheus/alertmanager.yml`, `frontend/Dockerfile`, `frontend/nginx.conf`, `frontend/nginx-security-headers.conf`, `docker-compose.prod.yml`, `docker-compose.staging.yml`, `docker-compose.e2e.yml`, `.env.example`, `.env.staging.example`, `.env.e2e.example`, `scripts/run-e2e.ps1`, `scripts/run-e2e.sh`, `scripts/backup-db.ps1`, `scripts/backup-db.sh`, `scripts/restore-db.ps1`, `scripts/restore-db.sh`, `scripts/verify-dr.ps1`, `frontend/playwright.config.ts`, `frontend/tsconfig.e2e.json`, `frontend/e2e/**/*`, `docs/deployment/monitoring-and-alerting.md`, `docs/deployment/docker-deployment.md`, `docs/deployment/e2e-acceptance.md`, `docs/deployment/database-backup-and-restore.md`, `docs/deployment/disaster-recovery.md`.
- **6. Required Work:** Document all R1A endpoints, decimal strings, `400`/`409`/`410`/`422` schemas; verify live `/actuator/prometheus` metric names & align `alerts.yml`; execute CI Maven verify + Vite build + Docker Compose staging validation + `scripts/backup-db.*` & `restore-db.*` smoke test + Playwright acceptance.
- **7. Dependencies:** `M5` & `M7` complete.
- **8. DB Implications:** Validates `docker-compose.prod.yml` Flyway bootstrap (`V1`–`V5.1`).
- **9. API/Frontend Implications:** Authoritative OpenAPI contract ready for R1B work.
- **10. Security/Integrity:** Verify management port `8081` isolation & Nginx proxy headers remain intact.
- **11. Required Tests:** Full CI matrix + Docker stack health + browser acceptance + DR restore check.
- **12. Acceptance Criteria:** All R1A acceptance criteria in [R1A_IMPLEMENTATION_PLAN.md §7](R1A_IMPLEMENTATION_PLAN.md#7-release-acceptance-criteria-phase-8-gate) verified passing.
- **13. Verification:** `./mvnw clean verify -B` + `npm run build` + `docker compose -f docker-compose.prod.yml config` + live smoke checks.
- **14. Risks/Rollback:** `R1A-RISK-04` alert queries verified against live `/actuator/prometheus` scrape output before tag.
