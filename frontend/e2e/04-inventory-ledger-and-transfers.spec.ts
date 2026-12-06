import { expect, test } from '@playwright/test';
import { readRunState } from './support/env.ts';
import { createProductViaApi, createWarehouseViaApi, loginAdminApi } from './support/api-seed.ts';
import { getPersistedBalance } from './support/db-helper.ts';
import { attachDiagnostics, loginViaUi, sidebarLink } from './support/ui-helpers.ts';

test.describe('Inventory Movements, Double-Entry Ledger & Transfer Conservation', () => {
  test('executes opening balance, decimal receipt, negative adjustment, rejects fractional on discrete SKU, and verifies transfer conservation', async ({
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

    const fractionalSku = `E2E-${state.runId}-RESIN`;
    const discreteSku = `E2E-${state.runId}-UNIT`;
    const whSrcCode = `E2E-${state.runId}-S1`.slice(0, 20);
    const whDstCode = `E2E-${state.runId}-D2`.slice(0, 20);

    const fracProd = await createProductViaApi(page, token, state.primaryOrgId, {
      sku: fractionalSku,
      name: `Epoxy Resin ${state.runId}`,
      baseUom: 'KG',
      allowFractional: true,
      reorderThreshold: '15',
    });
    const discProd = await createProductViaApi(page, token, state.primaryOrgId, {
      sku: discreteSku,
      name: `Packaged Crate ${state.runId}`,
      baseUom: 'BOX',
      allowFractional: false,
    });
    const whSrc = await createWarehouseViaApi(page, token, state.primaryOrgId, {
      code: whSrcCode,
      name: `E2E Source Hub ${state.runId}`,
      priority: 1,
    });
    const whDst = await createWarehouseViaApi(page, token, state.primaryOrgId, {
      code: whDstCode,
      name: `E2E Destination Hub ${state.runId}`,
      priority: 2,
    });

    await loginViaUi(page, state.users.admin.email, state.users.admin.password);
    await sidebarLink(page, 'Inventory & Ledger').click();
    await expect(page).toHaveURL(/\/app\/inventory/);

    // 1. Validate client rejects fractional quantity on discrete SKU
    await page.getByRole('button', { name: 'Opening Balance' }).click();
    let dialog = page.getByRole('dialog');
    await dialog.getByLabel('Product').selectOption(discProd.id);
    await dialog.getByLabel('Facility').selectOption(whSrc.id);
    await dialog.getByLabel(/Initial Quantity/).fill('2.5');
    await dialog.getByRole('button', { name: 'Record Opening Balance' }).click();
    await expect(dialog.getByText(/whole number/i)).toBeVisible();
    await dialog.getByRole('button', { name: 'Cancel' }).click();

    // 2. Record Opening Balance on fractional SKU: 12.5 KG
    await page.getByRole('button', { name: 'Opening Balance' }).click();
    dialog = page.getByRole('dialog');
    await dialog.getByLabel('Product').selectOption(fracProd.id);
    await dialog.getByLabel('Facility').selectOption(whSrc.id);
    await dialog.getByLabel(/Initial Quantity/).fill('12.5');
    await dialog.getByLabel('Notes').fill(`OPEN-${state.runId}`);
    const [openRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/inventory/opening-balances') && r.request().method() === 'POST'),
      dialog.getByRole('button', { name: 'Record Opening Balance' }).click(),
    ]);
    expect(openRes.status()).toBe(201);

    // 3. Receive Stock: +7.5 KG => 20.0 KG
    await page.getByRole('button', { name: 'Receive Stock' }).click();
    dialog = page.getByRole('dialog');
    await dialog.getByLabel('Product').selectOption(fracProd.id);
    await dialog.getByLabel('Destination Facility').selectOption(whSrc.id);
    await dialog.getByLabel(/Quantity to Receive/).fill('7.5');
    await dialog.getByLabel('Notes / PO Number').fill(`RCV-${state.runId}`);
    const [rcvRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/inventory/receipts') && r.request().method() === 'POST'),
      dialog.getByRole('button', { name: 'Confirm Receipt' }).click(),
    ]);
    expect(rcvRes.status()).toBe(201);

    // 4. Adjust Stock: -2.25 KG => 17.75 KG
    await page.getByRole('button', { name: 'Adjust Stock' }).click();
    dialog = page.getByRole('dialog');
    await dialog.getByLabel('Product').selectOption(fracProd.id);
    await dialog.getByLabel('Facility').selectOption(whSrc.id);
    await dialog.getByLabel(/Delta/).fill('-2.25');
    await dialog.getByLabel('Mandatory Adjustment Reason').fill(`Cycle variance audit ${state.runId}`);
    const [adjRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/inventory/adjustments') && r.request().method() === 'POST'),
      dialog.getByRole('button', { name: 'Apply Adjustment' }).click(),
    ]);
    expect(adjRes.status()).toBe(201);

    await page.locator('#inventory-search').fill(fractionalSku);
    const srcBalRow = page.locator('tbody tr', { hasText: whSrcCode });
    await expect(srcBalRow).toContainText('17.75 KG');

    // 5. Verify Transaction Ledger History entries match persisted movement trail
    await page.getByRole('button', { name: 'Transaction Ledger History' }).click();
    await expect(page.locator('tbody tr', { hasText: `OPEN-${state.runId}` })).toContainText('OPENING_BALANCE');
    await expect(page.locator('tbody tr', { hasText: `RCV-${state.runId}` })).toContainText('RECEIPT');
    await expect(page.locator('tbody tr', { hasText: `Cycle variance audit ${state.runId}` })).toContainText('ADJUSTMENT');

    // 6. Execute Inter-Warehouse Transfer of 5.25 KG from whSrc -> whDst
    await sidebarLink(page, 'Transfers').click();
    await expect(page).toHaveURL(/\/app\/transfers/);

    await page.getByRole('button', { name: 'Execute Transfer' }).click();
    dialog = page.getByRole('dialog');
    await dialog.getByLabel('Source Facility').selectOption(whSrc.id);
    await dialog.getByLabel('Destination Facility').selectOption(whDst.id);
    const transferNotes = `XFER-${state.runId}-RELOCATE`;
    await dialog.getByLabel('Transfer Notes / Authorization').fill(transferNotes);
    await dialog.getByLabel('Product for line 1').selectOption(fracProd.id);
    await dialog.getByLabel('Quantity for line 1').fill('5.25');

    const [xferRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/transfers') && r.request().method() === 'POST'),
      dialog.getByRole('button', { name: 'Execute Relocation' }).click(),
    ]);
    expect(xferRes.status()).toBe(201);
    const transferRow = page.locator('tbody tr', { hasText: transferNotes });
    await expect(transferRow).toContainText('1 product(s)');
    await expect(transferRow).toContainText('COMPLETED');

    // 7. Assert persisted DB conservation + UI reload parity (12.5 KG + 5.25 KG = 17.75 KG)
    const srcAfter = getPersistedBalance(state.pgContainer, state.primaryOrgId, fractionalSku, whSrcCode);
    const dstAfter = getPersistedBalance(state.pgContainer, state.primaryOrgId, fractionalSku, whDstCode);
    expect(srcAfter).toEqual({ onHand: 12.5, reserved: 0, available: 12.5 });
    expect(dstAfter).toEqual({ onHand: 5.25, reserved: 0, available: 5.25 });

    await sidebarLink(page, 'Inventory & Ledger').click();
    await page.reload();
    await page.locator('#inventory-search').fill(fractionalSku);
    await expect(page.locator('tbody tr', { hasText: whSrcCode })).toContainText('12.5 KG');
    await expect(page.locator('tbody tr', { hasText: whDstCode })).toContainText('5.25 KG');

    diag.assertClean();
  });
});
