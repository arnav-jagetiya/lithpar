import crypto from 'node:crypto';
import { expect, type Page } from '@playwright/test';
import { apiLoginDirect } from './ui-helpers.ts';

export async function createProductViaApi(
  page: Page,
  accessToken: string,
  orgId: string,
  params: {
    sku: string;
    name: string;
    baseUom?: string;
    allowFractional?: boolean;
    reorderThreshold?: string;
  },
): Promise<{ id: string; sku: string }> {
  const res = await page.request.post('/api/products', {
    headers: {
      Authorization: `Bearer ${accessToken}`,
      'X-Organization-Id': orgId,
      'X-StockGuard-CSRF': '1',
      'Content-Type': 'application/json',
    },
    data: {
      sku: params.sku,
      name: params.name,
      description: 'E2E deterministic test SKU',
      baseUom: params.baseUom ?? 'UNIT',
      allowFractional: params.allowFractional ?? false,
      reorderThreshold: params.reorderThreshold ?? null,
    },
  });
  expect(res.status(), `Failed to create SKU ${params.sku}: ${await res.text()}`).toBe(201);
  return (await res.json()) as { id: string; sku: string };
}

export async function createWarehouseViaApi(
  page: Page,
  accessToken: string,
  orgId: string,
  params: { code: string; name: string; priority: number },
): Promise<{ id: string; code: string }> {
  const res = await page.request.post('/api/warehouses', {
    headers: {
      Authorization: `Bearer ${accessToken}`,
      'X-Organization-Id': orgId,
      'X-StockGuard-CSRF': '1',
      'Content-Type': 'application/json',
    },
    data: {
      code: params.code,
      name: params.name,
      location: 'E2E Test Campus',
      priority: params.priority,
    },
  });
  expect(res.status(), `Failed to create warehouse ${params.code}: ${await res.text()}`).toBe(201);
  return (await res.json()) as { id: string; code: string };
}

export async function receiveStockViaApi(
  page: Page,
  accessToken: string,
  orgId: string,
  params: { productId: string; warehouseId: string; quantity: string; notes?: string },
): Promise<void> {
  const res = await page.request.post('/api/inventory/receipts', {
    headers: {
      Authorization: `Bearer ${accessToken}`,
      'X-Organization-Id': orgId,
      'X-StockGuard-CSRF': '1',
      'Idempotency-Key': crypto.randomUUID(),
      'Content-Type': 'application/json',
    },
    data: {
      productId: params.productId,
      warehouseId: params.warehouseId,
      quantity: params.quantity,
      notes: params.notes ?? 'E2E initial receipt',
    },
  });
  expect(res.status(), `Failed to receive stock: ${await res.text()}`).toBe(201);
}

export async function loginAdminApi(
  page: Page,
  email: string,
  password: string,
  orgId: string,
): Promise<string> {
  const auth = await apiLoginDirect(page, email, password);
  const matching = auth.organizations.find((o) => o.id === orgId);
  expect(matching, `Admin not a member of org ${orgId}`).toBeTruthy();
  return auth.accessToken;
}
