# ADR-017: Procurement, Goods Receiving, and Immutable Receipt Corrections

| Field | Value |
|---|---|
| **Status** | Accepted (R1B Scope; Costing Valuation Deferred to R2) |
| **Date** | 2026-12-05 |
| **Authoritative Reference** | [ENGINEERING_BLUEPRINT.md §7](../ENGINEERING_BLUEPRINT.md#7-procurement-and-receiving-rules) |

---

## Context

STOCKGUARD currently accepts inbound stock solely via ad-hoc `InventoryService.receiveStock`. Growing wholesale distributors require structured vendor purchase orders (`suppliers`, `purchase_orders`, `purchase_order_items`), partial/full dock receiving (`goods_receipts`, `goods_receipt_items`), damaged/rejected item tracking, duplicate vendor reference prevention, and safe correction of dock entry mistakes without violating append-only ledger integrity or creating contradictory PO/inventory numbers.

---

## Decision

1. **Entities & Immutability:**
   - Add `suppliers`, `purchase_orders`, `purchase_order_items`, `purchase_order_amendments` (append-only), `goods_receipts`, `goods_receipt_items`, `goods_receipt_corrections`, and `goods_receipt_correction_items`.
   - Protect `purchase_order_amendments`, `goods_receipts`, `goods_receipt_items`, `goods_receipt_corrections`, and `goods_receipt_correction_items` via `V2` `prevent_immutable_table_mutation()` DB triggers.
2. **Cumulative Receiving Limit & `RECEIVED` Meaning:**
   - `goods_receipt_items` separates `accepted_quantity`, `damaged_quantity`, and `rejected_quantity` (`sum > 0`).
   - Only `accepted_quantity` increments `inventory_balances.on_hand` and writes `+RECEIPT` ledger entries; `damaged` and `rejected` remain recorded dock evidence and never inflate stock.
   - `purchase_order_items` enforces DB `CHECK (accepted_quantity + damaged_quantity + rejected_quantity <= ordered_quantity)` (`422` on over-receive).
   - **`RECEIVED`** denotes 100% quantity-accounted (`accepted + damaged + rejected == ordered` on all lines), not 100% usable stock. UI explicitly displays `Ordered / Accepted / Damaged+Rejected / Remaining`.
3. **Non-Exceptional Supplier Reference Uniqueness Across POs:**
   - `goods_receipts` carries `supplier_id` constrained via composite FK `(organization_id, purchase_order_id, supplier_id)` to `purchase_orders`.
   - Enforces `UNIQUE (organization_id, supplier_id, normalized_supplier_reference) WHERE normalized_supplier_reference IS NOT NULL` via `INSERT ... ON CONFLICT DO NOTHING RETURNING id` **prior** to balance/child writes, turning cross-PO concurrent duplicate references into clean Option A `409` idempotent outcomes without transaction abort.
   - **Recommended R1B Namespace Default (`DEC-01`):** Delivery challan / packing-slip reference is the primary dock `supplier_reference` sharing one normalized namespace per `(organization_id, supplier_id)`; vendor invoice reconciliation is deferred to R2 if needed. *(Unresolved business assumption: assumes vendors do not issue matching bare numbers across distinct challans and invoices without prefixes.)*
4. **Authorized `RECEIVED` Reopening & Receipt Corrections (Three Outcomes):**
   - Authorized Managers (`procurement:submit`) may reopen `RECEIVED` POs (`RECEIVED → PARTIALLY_RECEIVED` or `SUBMITTED`) via `POST /api/purchase-orders/{id}/amend` (`new_ordered >= accounted`, reason required, active master check, immutable `purchase_order_amendments` row). `first_completed_at` stays immutable; `completed_at` resets to `NULL` until recompleted.
   - **Receipt Corrections (`procurement:correct_receipt`):**
     - **Case 1 (`available >= accepted_correction`):** Posts immutable `goods_receipt_corrections`, decrements `on_hand` (`RECEIPT_CORRECTION` ledger), decrements `po_items`, and recomputes `PO.status` across all lines (`RECEIVED → PARTIALLY_RECEIVED / SUBMITTED`, blocked on `CLOSED_SHORT`/`CANCELLED`).
     - **Case 2 (`available < accepted_correction`):** Rejects with `409 CORRECTION_BLOCKED_BY_COMMITTED_STOCK`, logs `RECEIPT_CORRECTION_BLOCKED` atomically with cached idempotency failure (zero synthetic `ADJUSTMENT` stock fabrication!).
     - **Case 3 (Post-acceptance Vendor Returns / Physical Variances):** Real physical counts use `inventory:adjust`; commercial supplier returns (`RMA/RTV`) wait for **R2**.
5. **Defer Costing & Valuation to R2:** R1B captures immutable `unit_cost` snapshots on POs/receipts; FIFO vs. Moving Weighted Average (`AVCO`) is gated on an R2 costing ADR.

---

## Consequences

- **Benefits:** Complete mathematical parity between `purchase_order_items`, immutable receipt/correction docs, and `inventory_ledger_entries`; prevents cross-PO duplicate vendor invoices/challans concurrently; zero synthetic inventory fabrication.
- **Trade-offs:** Replacements for damaged receipts require an explicit Manager PO amendment (`ordered_quantity` increase) in R1B rather than an automated replacement-entitlement ledger.
