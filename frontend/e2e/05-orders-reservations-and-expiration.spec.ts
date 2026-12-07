import { expect, test } from '@playwright/test';
import { readRunState } from './support/env.ts';
import {
  createProductViaApi,
  createWarehouseViaApi,
  loginAdminApi,
  receiveStockViaApi,
} from './support/api-seed.ts';
import { expireActiveReservationForOrder, getPersistedBalance } from './support/db-helper.ts';
import { attachDiagnostics, loginViaUi, sidebarLink } from './support/ui-helpers.ts';

test.describe('Orders, Multi-Warehouse Reservations, Release & Worker Expiration', () => {
  test('allocates across multiple warehouses, releases & re-reserves PENDING order, confirms & fulfills, and expires stale hold', async ({
    page,
  }) => {
    const diag = attachDiagnostics(page);
    const state = readRunState();
    const token = await loginAdminApi(
      page,
      state.users.admin.email,
      state.users.admin.password,
      state.primaryOrgId,
    );

    const sku = `E2E-${state.runId}-WIRE`;
    const wh1Code = `E2E-${state.runId}-A1`.slice(0, 20);
    const wh2Code = `E2E-${state.runId}-A2`.slice(0, 20);

    const product = await createProductViaApi(page, token, state.primaryOrgId, {
      sku,
      name: `Copper Wire ${state.runId}`,
      baseUom: 'M',
      allowFractional: true,
    });
    const wh1 = await createWarehouseViaApi(page, token, state.primaryOrgId, {
      code: wh1Code,
      name: `E2E Split North ${state.runId}`,
      priority: 1,
    });
    const wh2 = await createWarehouseViaApi(page, token, state.primaryOrgId, {
      code: wh2Code,
      name: `E2E Split South ${state.runId}`,
      priority: 2,
    });

    // Seed split stock: 10 M in Tier 1 + 10 M in Tier 2 = 20 M total
    await receiveStockViaApi(page, token, state.primaryOrgId, {
      productId: product.id,
      warehouseId: wh1.id,
      quantity: '10',
    });
    await receiveStockViaApi(page, token, state.primaryOrgId, {
      productId: product.id,
      warehouseId: wh2.id,
      quantity: '10',
    });

    await loginViaUi(page, state.users.admin.email, state.users.admin.password);
    await sidebarLink(page, 'Orders').click();
    await expect(page).toHaveURL(/\/app\/orders/);

    // Verify deprecated FULFILLING status does not appear in order status filter options
    const statusFilter = page.getByLabel('Filter by Status');
    await expect(statusFilter).toBeVisible();
    const statusFilterOptions = await statusFilter.locator('option').allInnerTexts();
    expect(statusFilterOptions.join('|')).not.toContain('FULFILLING');
    expect(statusFilterOptions.join('|')).toContain('Expired');

    // 1. Create Primary Order needing 12.5 M (forces split allocation: 10 M @ Tier 1 + 2.5 M @ Tier 2)
    const custRefMain = `CUST-${state.runId}-MAIN`;
    await page.getByRole('button', { name: 'Create Order' }).click();
    let dialog = page.getByRole('dialog');
    await dialog.getByLabel('Customer Reference').fill(custRefMain);
    await dialog.getByLabel('Order product line 1').selectOption(product.id);
    await dialog.getByLabel('Order quantity line 1').fill('12.5');
    await dialog.getByLabel('Unit price line 1').fill('20.00');

    const [createOrderRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/orders') && r.request().method() === 'POST'),
      dialog.getByRole('button', { name: 'Submit Order' }).click(),
    ]);
    expect(createOrderRes.status()).toBe(201);
    const createdMainOrder = (await createOrderRes.json()) as { id: string; orderNumber: string };

    const mainRow = page.locator('tbody tr', { hasText: custRefMain });
    await expect(mainRow).toContainText('PENDING');

    // Reserve stock via Orders row CTA
    const [reserveRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/reserve') && r.request().method() === 'POST'),
      mainRow.getByRole('button', { name: 'Reserve' }).click(),
    ]);
    expect(reserveRes.status()).toBe(200);

    // Inspect Reservations page for split allocation breakdown (10 M + 2.5 M)
    await sidebarLink(page, 'Reservations').click();
    await expect(page).toHaveURL(/\/app\/reservations/);
    await page.getByLabel('Lookup By').selectOption('order');
    await page.getByLabel('Enter Order ID (UUID)').fill(createdMainOrder.id);
    await page.getByRole('button', { name: 'Lookup Allocation' }).click();

    await expect(page.getByText('ACTIVE', { exact: true }).first()).toBeVisible();
    await expect(page.locator('tbody tr', { hasText: wh1Code })).toContainText('10 M');
    await expect(page.locator('tbody tr', { hasText: wh2Code })).toContainText('2.5 M');

    // Release active reservation manually -> RELEASED and ATP restored
    await page.getByRole('button', { name: 'Release Reservation' }).click();
    dialog = page.getByRole('dialog');
    const [releaseRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/release') && r.request().method() === 'POST'),
      dialog.getByRole('button', { name: 'Release Reservation' }).click(),
    ]);
    expect(releaseRes.status()).toBe(200);
    await expect(page.getByText('RELEASED', { exact: true }).first()).toBeVisible();

    expect(getPersistedBalance(state.pgContainer, state.primaryOrgId, sku, wh1Code)).toEqual({
      onHand: 10,
      reserved: 0,
      available: 10,
    });

    // Re-Reserve directly on Reservations page -> ACTIVE again
    const [reReserveRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/reserve') && r.request().method() === 'POST'),
      page.getByRole('button', { name: 'Re-Reserve Stock' }).click(),
    ]);
    expect(reReserveRes.status()).toBe(200);
    await expect(page.getByText('ACTIVE', { exact: true }).first()).toBeVisible();

    // Confirm and Fulfill order on Orders page -> onHand deducted
    await sidebarLink(page, 'Orders').click();
    const orderRowAfter = page.locator('tbody tr', { hasText: custRefMain });

    const [confirmRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/confirm') && r.request().method() === 'POST'),
      orderRowAfter.getByRole('button', { name: 'Confirm' }).click(),
    ]);
    expect(confirmRes.status()).toBe(200);
    await expect(orderRowAfter).toContainText('CONFIRMED');

    const [fulfillRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/fulfill') && r.request().method() === 'POST'),
      orderRowAfter.getByRole('button', { name: 'Fulfill' }).click(),
    ]);
    expect(fulfillRes.status()).toBe(200);
    await expect(orderRowAfter).toContainText('FULFILLED');

    // Verify deducted persisted balances: wh1 (10 - 10 = 0), wh2 (10 - 2.5 = 7.5)
    expect(getPersistedBalance(state.pgContainer, state.primaryOrgId, sku, wh1Code)).toEqual({
      onHand: 0,
      reserved: 0,
      available: 0,
    });
    expect(getPersistedBalance(state.pgContainer, state.primaryOrgId, sku, wh2Code)).toEqual({
      onHand: 7.5,
      reserved: 0,
      available: 7.5,
    });

    // 2. Real Background Reservation Expiration Flow (3.5 M hold -> expires -> ATP restored)
    const custRefExpire = `CUST-${state.runId}-EXP`;
    await page.getByRole('button', { name: 'Create Order' }).click();
    dialog = page.getByRole('dialog');
    await dialog.getByLabel('Customer Reference').fill(custRefExpire);
    await dialog.getByLabel('Order product line 1').selectOption(product.id);
    await dialog.getByLabel('Order quantity line 1').fill('3.5');
    await dialog.getByLabel('Unit price line 1').fill('15.00');

    const [expOrderRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/orders') && r.request().method() === 'POST'),
      dialog.getByRole('button', { name: 'Submit Order' }).click(),
    ]);
    expect(expOrderRes.status()).toBe(201);
    const expOrder = (await expOrderRes.json()) as { id: string };

    const expRow = page.locator('tbody tr', { hasText: custRefExpire });
    const [expReserveRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/reserve') && r.request().method() === 'POST'),
      expRow.getByRole('button', { name: 'Reserve' }).click(),
    ]);
    expect(expReserveRes.status()).toBe(200);

    // Advance DB deadline behind active hold so real ReservationExpirationWorker (2s delay in E2E) expires it
    expireActiveReservationForOrder(state.pgContainer, expOrder.id);

    await expect(async () => {
      const checkRes = await page.request.get(`/api/orders/${expOrder.id}`, {
        headers: {
          Authorization: `Bearer ${token}`,
          'X-Organization-Id': state.primaryOrgId,
        },
      });
      expect(checkRes.status()).toBe(200);
      const body = (await checkRes.json()) as { status: string };
      expect(body.status).toBe('EXPIRED');
    }).toPass({ timeout: 20_000, intervals: [500, 1000, 1000, 1500] });

    // Confirm UI table reflects EXPIRED status and wh2 ATP fully restored (7.5 available, 0 reserved)
    await page.reload();
    await expect(page.locator('tbody tr', { hasText: custRefExpire })).toContainText('EXPIRED');
    expect(getPersistedBalance(state.pgContainer, state.primaryOrgId, sku, wh2Code)).toEqual({
      onHand: 7.5,
      reserved: 0,
      available: 7.5,
    });

    diag.assertClean();
  });
});
