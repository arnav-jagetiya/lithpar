import { apiClient, createIdempotencyKey } from './client';
import type {
  AdjustStockRequest,
  InventoryBalance,
  InventoryTransaction,
  OpeningBalanceRequest,
  ReceiveStockRequest,
} from '../types/inventory';
import type { ReconciliationReport } from '../types/discrepancy';

export async function getBalancesApi(
  productId?: string,
  warehouseId?: string,
  signal?: AbortSignal
): Promise<InventoryBalance[]> {
  const q = new URLSearchParams();
  if (productId) q.append('productId', productId);
  if (warehouseId) q.append('warehouseId', warehouseId);
  const qs = q.toString() ? `?${q.toString()}` : '';
  return apiClient<InventoryBalance[]>(`/api/inventory/balances${qs}`, { signal });
}

export async function getTransactionsApi(limit: number = 50, signal?: AbortSignal): Promise<InventoryTransaction[]> {
  return apiClient<InventoryTransaction[]>(`/api/inventory/transactions?limit=${limit}`, { signal });
}

export const listTransactionsApi = getTransactionsApi;

export async function receiveStockApi(
  data: ReceiveStockRequest,
  idempotencyKey: string = createIdempotencyKey()
): Promise<InventoryTransaction> {
  return apiClient<InventoryTransaction>('/api/inventory/receipts', {
    method: 'POST',
    body: JSON.stringify(data),
    idempotencyKey,
  });
}

export async function adjustStockApi(
  data: AdjustStockRequest,
  idempotencyKey: string = createIdempotencyKey()
): Promise<InventoryTransaction> {
  return apiClient<InventoryTransaction>('/api/inventory/adjustments', {
    method: 'POST',
    body: JSON.stringify(data),
    idempotencyKey,
  });
}

export async function initializeOpeningBalanceApi(
  data: OpeningBalanceRequest,
  idempotencyKey: string = createIdempotencyKey()
): Promise<InventoryTransaction> {
  return apiClient<InventoryTransaction>('/api/inventory/opening-balances', {
    method: 'POST',
    body: JSON.stringify(data),
    idempotencyKey,
  });
}

export const recordOpeningBalanceApi = initializeOpeningBalanceApi;

export async function triggerReconciliationSweepApi(
  idempotencyKey: string = createIdempotencyKey()
): Promise<ReconciliationReport> {
  return apiClient<ReconciliationReport>('/api/inventory/reconciliation/trigger', {
    method: 'POST',
    idempotencyKey,
  });
}
