# ADR-003: Explicit Row-Level Pessimistic Locking for Inventory Operations

| Field | Value |
|---|---|
| **Status** | Accepted |
| **Date** | 2026-11-02 (Updated 2026-11-03) |

> [!IMPORTANT]
> This is an architectural decision record. Nothing described here has been implemented or tested.

## Context

Concurrent inventory operations — reservations, fulfillments, adjustments, transfers — targeting the same product and warehouse combination can cause:

- **Lost updates** — two concurrent operations read the same balance, both compute a new value, and the second write overwrites the first.
- **Negative balances** — two concurrent reservations each see sufficient stock and both succeed, resulting in over-reservation.

Alternative concurrency strategies considered:

- **Optimistic locking (`@Version`)** — detects conflicts at commit time and requires retries; under high contention on popular products, this causes retry storms and degraded throughput.
- **Application-level locks (e.g., `synchronized`, `ReentrantLock`)** — do not work across multiple application instances; not viable for horizontal scaling.
- **Serializable isolation level** — too broad; serializes entire transactions, not just the contended rows; significant performance impact.

## Decision

Use **explicit row-level pessimistic locking** (`SELECT ... FOR UPDATE`) for all critical inventory mutations:

- All operations that read-then-modify inventory balances acquire a row-level lock before reading.
- `inventory_balances` strictly stores physical `on_hand` and logical `reserved`. Available inventory is strictly derived (`available = on_hand - reserved`) and is never an independently mutable stored balance column.
- Use **`READ COMMITTED`** transaction isolation level with explicit locking (not `SERIALIZABLE`).
- **Canonical Lock Ordering:** To prevent deadlocks, transactions locking multiple inventory balance rows must acquire locks strictly in ascending UUID order:
  1. `product_id ASC`
  2. `warehouse_id ASC`
- **Decoupling from Allocation Policy:** Business allocation priority (warehouse priority rank, complete line preference, code tie-breaker) determines *which* warehouses contribute stock, but database row locks are acquired strictly in canonical lock order (`product_id ASC, warehouse_id ASC`).
- **Lock Hierarchy Across Entities & Expiration Worker Alignment:** Transactions spanning multiple entities follow a strict lock hierarchy: `orders` before `reservations` before `inventory_balances` across confirmation, cancellation, fulfillment, and expiration. To eliminate lock-order reversal deadlocks with concurrent confirmations or cancellations, the background reservation expiration worker selects eligible `PENDING` orders first using `SELECT ... FROM orders o WHERE o.status = 'PENDING' AND EXISTS (...) FOR UPDATE OF o SKIP LOCKED`, then locks and revalidates the associated reservation (`SELECT ... FROM reservations ... FOR UPDATE`), and finally locks affected `inventory_balances` in canonical order (`product_id ASC, warehouse_id ASC`).

## Consequences

### Benefits

- **Prevents lost updates** — only one transaction can modify a given balance row at a time.
- **Prevents negative balances** — the lock ensures the balance check and update are atomic.
- **Serializes contending operations at the row level** — non-contending operations on different product/warehouse combinations proceed in parallel.
- **`FOR UPDATE SKIP LOCKED`** — enables concurrent expiration processing without blocking.
- **Deadlock risk reduction** — canonical lock ordering eliminates circular wait conditions among inventory balance rows across multi-item, multi-warehouse transactions. Transactions involving multiple tables (such as orders and reservations) can still encounter deadlocks under external contention, requiring application deadlock retry handling.

### Risks and Trade-offs

- **Lock wait latency** — contending transactions block until the lock holder commits; high contention on a single product can increase latency.
- **Discipline required** — developers must adhere strictly to the canonical lock order across all database mutation paths.

## Unresolved Questions

| # | Question |
|---|---|
| 1 | Deadlock retry and backoff configuration — exact retry limits, jitter formula, and exponential backoff parameters for handling unexpected lock wait timeouts or PostgreSQL `40P01` errors. |
| 2 | Performance benchmarks under contention — what is the acceptable latency ceiling under peak concurrent reservation requests for a single hot product? |

---

## v1.1 Amendment (2026-12-05 — Tiered Lock Ordering, Deactivation Serialization & `FOR KEY SHARE` Closure)

> [!IMPORTANT]
> **Status:** Accepted Amendment for R1A/R1B (implemented partially via `OrderService`, `ReservationService`, `TransferService`; legacy gaps documented in `InventoryService`, `ProductService`, and `WarehouseService`). See [ENGINEERING_BLUEPRINT.md §5](../ENGINEERING_BLUEPRINT.md#5-transaction-and-concurrency-architecture).

### Updated Decision
1. **Six-Tier Co-Locking Hierarchy (`READ COMMITTED`):**
   - `Tier 1` (Idempotency): `idempotency_records`
   - `Tier 2` (Order Aggregate): `orders FOR UPDATE` → `reservations (ACTIVE) FOR UPDATE`
   - `Tier 3` (PO Aggregate): `purchase_orders FOR UPDATE` → `purchase_order_items (id ASC) FOR UPDATE` → `goods_receipts FOR SHARE` *(when correcting receipts)*
   - `Tier 4` (Master Entities): `suppliers FOR SHARE / FOR NO KEY UPDATE` → `warehouses (id ASC) FOR SHARE / FOR NO KEY UPDATE` → `products (id ASC) FOR SHARE / FOR NO KEY UPDATE`
   - `Tier 5` (Stock Cells): `inventory_balances (product_id ASC, warehouse_id ASC) FOR UPDATE / FOR SHARE`
   - `Tier 6` (Append-Only Child Inserts): Implicit PostgreSQL FK `FOR KEY SHARE` on parent rows
2. **Closing the PostgreSQL 16 `FOR KEY SHARE` vs `FOR NO KEY UPDATE` Deactivation Race:**
   - Because child FK `INSERT`s acquire `FOR KEY SHARE` (which is **compatible** with `FOR NO KEY UPDATE` used by catalog deactivation), relying solely on FK checks allows a concurrent `createPurchaseOrder`/`createOrder` to reference a concurrently deactivated product/warehouse/supplier.
   - **Mandate:** All dependency creators (`InventoryService`, `TransferService`, `OrderService.createOrder`, `ReservationService`, `PurchaseOrderService`, `GoodsReceiptService`) **must explicitly lock referenced `suppliers`, `warehouses (id ASC)`, and `products (id ASC)` using `FOR SHARE`** before checking `active = true` and before mutating balances or inserting child rows.
   - All deactivations (`Product`, `Warehouse`, `Supplier`) lock the target master row **`FOR NO KEY UPDATE` first**, verify stock/allocations (`inventory_balances FOR SHARE`), and execute **lock-free plain MVCC `SELECT EXISTS`** checks against open orders/POs under `READ COMMITTED` (avoiding `Tier 4 → Tier 3/Tier 2` reverse lock edges).
3. **Non-Exceptional Uniqueness Claim Before Balance Locks:** On `GoodsReceipt` creation, `INSERT INTO goods_receipts ... ON CONFLICT (organization_id, supplier_id, normalized_supplier_reference) DO NOTHING RETURNING id` executes **before** `ensureBalanceRowExists` and `inventory_balances FOR UPDATE` so concurrent POs sharing a supplier reference serialize on the unique index without creating a cross-lock cycle with `inventory_balances`.
4. **Honest Concurrency Claim:** Canonical ordering eliminates known circular-wait cycles across inventory, transfer, reservation, procurement, and deactivation domains, verified via `CountDownLatch` Testcontainers suites; system-wide deadlock impossibility is **not** claimed. Unexpected `40P01`/`40001` failures roll back the entire `TransactionTemplate(REQUIRES_NEW)` attempt and retry up to 3 attempts with backoff + jitter (`TransferService.isTransientLockFailure` pattern).
