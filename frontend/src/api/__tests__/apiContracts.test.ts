import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { ApiError, apiClient, createIdempotencyKey, setAuthToken, setActiveOrganizationId } from '../client';
import { createOrderApi, fulfillOrderApi } from '../orders';
import { releaseOrderReservationApi, releaseReservationApi } from '../reservations';
import { activateProductApi } from '../products';
import { activateWarehouseApi } from '../warehouses';
import { getOrganizationSettingsApi, updateOrganizationSettingsApi } from '../organizations';
import { triggerReconciliationApi } from '../reconciliation';
import { executeTransferApi } from '../transfers';
import { receiveStockApi, adjustStockApi, initializeOpeningBalanceApi } from '../inventory';
import {
  resolvePayloadBoundKey,
  resetPayloadBoundKey,
  resolveMutationError,
  resolveExpiredResourcePath,
  type PayloadBoundKeyEntry,
} from '../../utils/idempotency';

describe('M6 API contracts, idempotency keys & structured error parsing', () => {
  const fetchMock = vi.fn();

  beforeEach(() => {
    vi.stubGlobal('fetch', fetchMock);
    setAuthToken('test-token');
    setActiveOrganizationId('org-1');
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    setAuthToken(null);
    setActiveOrganizationId(null);
    vi.clearAllMocks();
  });

  it('generates UUID v4 idempotency keys and parses 409/410 structured ApiError payloads', async () => {
    const key = createIdempotencyKey();
    expect(key).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i);

    fetchMock.mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          timestamp: '2026-06-15T10:00:00Z',
          status: 409,
          error: 'Conflict',
          code: 'PRODUCT_HAS_ACTIVE_STOCK',
          message: 'Cannot deactivate product with active on-hand or reserved stock.',
          path: '/api/products/prod-1',
          resourceType: 'PRODUCT',
          resourceId: 'prod-1',
          details: { totalOnHand: '12.5', totalReserved: '2' },
        }),
        { status: 409, headers: { 'Content-Type': 'application/json' } }
      )
    );

    await expect(apiClient('/api/products/prod-1', { method: 'DELETE' })).rejects.toSatisfy((err: unknown) => {
      if (!(err instanceof ApiError)) return false;
      expect(err.status).toBe(409);
      expect(err.payload?.code).toBe('PRODUCT_HAS_ACTIVE_STOCK');
      expect(err.payload?.resourceType).toBe('PRODUCT');
      expect(err.payload?.resourceId).toBe('prod-1');
      expect(err.payload?.details?.totalOnHand).toBe('12.5');
      return true;
    });
  });

  it('sends Idempotency-Key on mutating order and reservation release endpoints', async () => {
    fetchMock.mockImplementation(() =>
      Promise.resolve(new Response(JSON.stringify({ id: 'res-1' }), { status: 200 }))
    );

    await createOrderApi(
      { currency: 'INR', items: [{ productId: 'prod-1', quantity: '2.5', unitPrice: 100 }] },
      'custom-key-1'
    );
    await fulfillOrderApi('ord-1', 'custom-key-2');
    await releaseReservationApi('res-1', 'custom-key-3');
    await releaseOrderReservationApi('ord-1', 'custom-key-4');
    await activateProductApi('prod-1');
    await activateWarehouseApi('wh-1');
    await getOrganizationSettingsApi();
    await updateOrganizationSettingsApi({ defaultCurrency: 'INR', timezone: 'Asia/Kolkata' });
    await triggerReconciliationApi('custom-sweep-key');
    await executeTransferApi(
      { sourceWarehouseId: 'wh-1', destinationWarehouseId: 'wh-2', items: [{ productId: 'prod-1', quantity: '2' }] },
      'custom-transfer-key'
    );
    await receiveStockApi({ productId: 'prod-1', warehouseId: 'wh-1', quantity: '5' }, 'custom-receive-key');
    await adjustStockApi({ productId: 'prod-1', warehouseId: 'wh-1', delta: '-1', reason: 'Cycle count' }, 'custom-adjust-key');
    await initializeOpeningBalanceApi({ productId: 'prod-1', warehouseId: 'wh-1', quantity: '10' }, 'custom-opening-key');

    expect(fetchMock).toHaveBeenCalledTimes(13);
    const headerOf = (callIdx: number, header: string) => {
      const init = fetchMock.mock.calls[callIdx]?.[1] as RequestInit | undefined;
      return init?.headers instanceof Headers ? init.headers.get(header) : undefined;
    };

    expect(headerOf(0, 'Idempotency-Key')).toBe('custom-key-1');
    expect(headerOf(1, 'Idempotency-Key')).toBe('custom-key-2');
    expect(headerOf(2, 'Idempotency-Key')).toBe('custom-key-3');
    expect(headerOf(3, 'Idempotency-Key')).toBe('custom-key-4');
    expect(fetchMock.mock.calls[2][0]).toBe('/api/reservations/res-1/release');
    expect(fetchMock.mock.calls[3][0]).toBe('/api/orders/ord-1/release');
    expect(fetchMock.mock.calls[4][0]).toBe('/api/products/prod-1/activate');
    expect(fetchMock.mock.calls[5][0]).toBe('/api/warehouses/wh-1/activate');
    expect(fetchMock.mock.calls[6][0]).toBe('/api/organizations/current/settings');
    expect(fetchMock.mock.calls[7][1]?.method).toBe('PATCH');
    expect(headerOf(8, 'Idempotency-Key')).toBe('custom-sweep-key');
    expect(fetchMock.mock.calls[8][0]).toBe('/api/inventory/reconciliation/trigger');
    expect(headerOf(9, 'Idempotency-Key')).toBe('custom-transfer-key');
    expect(fetchMock.mock.calls[9][0]).toBe('/api/transfers');
    expect(headerOf(10, 'Idempotency-Key')).toBe('custom-receive-key');
    expect(headerOf(11, 'Idempotency-Key')).toBe('custom-adjust-key');
    expect(headerOf(12, 'Idempotency-Key')).toBe('custom-opening-key');
  });

  it('reuses payload-bound Idempotency-Key on identical retries, rotates on edits or 409 conflict, and resolves 410 recovery paths', () => {
    const keyRef: { current: PayloadBoundKeyEntry | null } = { current: null };

    const key1 = resolvePayloadBoundKey(keyRef, 'order:create', {
      currency: 'USD',
      items: [{ productId: 'p1', quantity: '2.5', unitPrice: '10' }],
    });
    const key1Retry = resolvePayloadBoundKey(keyRef, 'order:create', {
      items: [{ unitPrice: '10', quantity: '2.5', productId: 'p1' }],
      currency: 'USD',
    });
    expect(key1Retry).toBe(key1);

    // Changing any field rotates the key automatically
    const key2 = resolvePayloadBoundKey(keyRef, 'order:create', {
      currency: 'USD',
      items: [{ productId: 'p1', quantity: '3', unitPrice: '10' }],
    });
    expect(key2).not.toBe(key1);

    // 409 IDEMPOTENCY_KEY_CONFLICT clears ref and provides new key
    const conflictErr = new ApiError(409, 'Conflict', {
      status: 409,
      code: 'IDEMPOTENCY_KEY_CONFLICT',
      message: 'Payload mismatch',
    });
    const conflictResolution = resolveMutationError(conflictErr, keyRef, 'fallback');
    expect(conflictResolution.expiredResource).toBeNull();
    expect(conflictResolution.message).toMatch(/conflicted with an earlier payload/i);
    expect(keyRef.current).toBeNull();

    // 410 IDEMPOTENCY_RECORD_EXPIRED extracts recovery route & rotates key
    resolvePayloadBoundKey(keyRef, 'order:create', { currency: 'EUR' });
    const expiredErr = new ApiError(410, 'Expired', {
      status: 410,
      code: 'IDEMPOTENCY_RECORD_EXPIRED',
      message: 'Idempotency record expired',
      resourceType: 'ORDER',
      resourceId: 'ord-999',
    });
    const expiredResolution = resolveMutationError(expiredErr, keyRef, 'fallback');
    expect(expiredResolution.expiredResource).toEqual({
      resourceType: 'ORDER',
      resourceId: 'ord-999',
      routePath: '/app/orders',
    });
    expect(resolveExpiredResourcePath('TRANSFER')).toBe('/app/transfers');
    expect(resolveExpiredResourcePath('INVENTORY')).toBe('/app/inventory');
    expect(resolveExpiredResourcePath('RESERVATION')).toBe('/app/reservations');
    expect(resolveExpiredResourcePath('RECONCILIATION')).toBe('/app/reconciliation');

    resetPayloadBoundKey(keyRef);
    expect(keyRef.current).toBeNull();
  });
});
