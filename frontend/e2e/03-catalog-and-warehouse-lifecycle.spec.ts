import { expect, test } from '@playwright/test';
import { readRunState } from './support/env.ts';
import { getPersistedBalance } from './support/db-helper.ts';
import { attachDiagnostics, loginViaUi, sidebarLink } from './support/ui-helpers.ts';

test.describe('Product Catalog UOM Immutability, Warehouses & Lifecycle Recovery', () => {
  test('creates fractional/discrete SKUs and warehouses, locks UOM after usage history, shows 409 stock conflict recovery, and reactivates entities', async ({
    page,
  }) => {
    const diag = attachDiagnostics(page);
    const state = readRunState();

    const discreteSku = `E2E-${state.runId}-BOLT`;
    const fractionalSku = `E2E-${state.runId}-STEEL`;
    const disposableSku = `E2E-${state.runId}-DISP`;
    const whPrimaryCode = `E2E-${state.runId}-W1`.slice(0, 20);
    const whDisposableCode = `E2E-${state.runId}-WD`.slice(0, 20);

    await loginViaUi(page, state.users.admin.email, state.users.admin.password);

    // 1. Create Primary Warehouse
    await sidebarLink(page, 'Warehouses').click();
    await expect(page).toHaveURL(/\/app\/warehouses/);

    for (const wh of [
      { code: whPrimaryCode, name: `E2E Primary Hub ${state.runId}`, priority: '1' },
      { code: whDisposableCode, name: `E2E Disposable Depot ${state.runId}`, priority: '9' },
    ]) {
      await page.getByRole('button', { name: 'Create Facility' }).click();
      const dialog = page.getByRole('dialog');
      await dialog.getByLabel('Facility Code').fill(wh.code);
      await dialog.getByLabel('Facility Name').fill(wh.name);
      await dialog.getByLabel('Location (Optional)').fill('Bengaluru Logistics Zone');
      await dialog.getByLabel('Allocation Priority (Lower integer = higher priority)').fill(wh.priority);
      const [res] = await Promise.all([
        page.waitForResponse((r) => r.url().includes('/api/warehouses') && r.request().method() === 'POST'),
        dialog.getByRole('button', { name: 'Add Facility' }).click(),
      ]);
      expect(res.status()).toBe(201);
      await expect(page.locator('tbody tr', { hasText: wh.code })).toBeVisible();
    }

    // Deactivate & Reactivate Disposable Warehouse lifecycle
    const whDispRow = page.locator('tbody tr', { hasText: whDisposableCode });
    await whDispRow.locator('button[title="Deactivate Facility"]').click();
    const whDeactivateDialog = page.getByRole('dialog');
    await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/warehouses/') && r.request().method() === 'DELETE'),
      whDeactivateDialog.getByRole('button', { name: 'Deactivate' }).click(),
    ]);
    await expect(whDispRow).toContainText('INACTIVE');

    await Promise.all([
      page.waitForResponse((r) => r.url().includes('/activate') && r.request().method() === 'POST'),
      whDispRow.locator('button[title="Activate Facility"]').click(),
    ]);
    await expect(whDispRow).toContainText('ACTIVE');

    // 2. Create Discrete, Fractional, and Disposable Products
    await sidebarLink(page, 'Catalog').click();
    await expect(page).toHaveURL(/\/app\/products/);

    // Discrete SKU (PCS, whole numbers only)
    await page.getByRole('button', { name: 'Create Product' }).click();
    let dialog = page.getByRole('dialog');
    await dialog.getByLabel('SKU Code').fill(discreteSku);
    await dialog.getByLabel('Product Name').fill(`Precision Bolt ${state.runId}`);
    await dialog.getByLabel('Base Unit of Measure (UOM)').selectOption('PCS');
    await dialog.getByLabel('Reorder Threshold (Optional)').fill('5');
    await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/products') && r.request().method() === 'POST'),
      dialog.getByRole('button', { name: 'Create Product' }).click(),
    ]);

    // Fractional SKU (KG, allowFractional = true)
    await page.getByRole('button', { name: 'Create Product' }).click();
    dialog = page.getByRole('dialog');
    await dialog.getByLabel('SKU Code').fill(fractionalSku);
    await dialog.getByLabel('Product Name').fill(`Alloy Steel Coil ${state.runId}`);
    await dialog.getByLabel('Allow fractional decimal quantities (up to 4 decimal places)').check();
    await dialog.getByLabel('Base Unit of Measure (UOM)').selectOption('KG');
    await dialog.getByLabel('Reorder Threshold (Optional)').fill('10.5');
    await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/products') && r.request().method() === 'POST'),
      dialog.getByRole('button', { name: 'Create Product' }).click(),
    ]);

    // Disposable SKU (zero stock -> deactivate + activate verification)
    await page.getByRole('button', { name: 'Create Product' }).click();
    dialog = page.getByRole('dialog');
    await dialog.getByLabel('SKU Code').fill(disposableSku);
    await dialog.getByLabel('Product Name').fill(`Disposable Packaging ${state.runId}`);
    await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/products') && r.request().method() === 'POST'),
      dialog.getByRole('button', { name: 'Create Product' }).click(),
    ]);

    await expect(page.locator('tbody tr', { hasText: discreteSku })).toContainText('Whole');
    await expect(page.locator('tbody tr', { hasText: fractionalSku })).toContainText('Fractional');

    // Before usage history exists, edit modal allows changing UOM/fractional
    const boltRow = page.locator('tbody tr', { hasText: discreteSku });
    await boltRow.locator('button[title="Edit Product"]').click();
    dialog = page.getByRole('dialog');
    await expect(dialog.getByLabel('Base Unit of Measure (UOM)')).toBeEnabled();
    await dialog.getByRole('button', { name: 'Cancel' }).click();

    // Deactivate & Activate disposable zero-stock SKU cleanly
    const dispRow = page.locator('tbody tr', { hasText: disposableSku });
    await dispRow.locator('button[title="Deactivate Product"]').click();
    await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/products/') && r.request().method() === 'DELETE'),
      page.getByRole('dialog').getByRole('button', { name: 'Deactivate' }).click(),
    ]);
    await expect(dispRow).toContainText('INACTIVE');
    await Promise.all([
      page.waitForResponse((r) => r.url().includes('/activate') && r.request().method() === 'POST'),
      dispRow.locator('button[title="Activate Product"]').click(),
    ]);
    await expect(dispRow).toContainText('ACTIVE');

    // 3. Receive stock for discreteSku so hasUsageHistory becomes true
    await sidebarLink(page, 'Inventory & Ledger').click();
    await expect(page).toHaveURL(/\/app\/inventory/);

    await page.getByRole('button', { name: 'Receive Stock' }).click();
    dialog = page.getByRole('dialog');
    const prodSelect = dialog.getByLabel('Product');
    const boltVal = await prodSelect
      .locator('option', { hasText: discreteSku })
      .getAttribute('value');
    expect(boltVal).toBeTruthy();
    await prodSelect.selectOption(boltVal!);

    const whSelect = dialog.getByLabel('Destination Facility');
    const whVal = await whSelect
      .locator('option', { hasText: whPrimaryCode })
      .getAttribute('value');
    expect(whVal).toBeTruthy();
    await whSelect.selectOption(whVal!);

    await dialog.getByLabel(/Quantity to Receive/).fill('25');
    await dialog.getByLabel('Notes / PO Number').fill(`PO-${state.runId}-BOLT`);
    const [recvRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/inventory/receipts') && r.request().method() === 'POST'),
      dialog.getByRole('button', { name: 'Confirm Receipt' }).click(),
    ]);
    expect(recvRes.status()).toBe(201);

    const persisted = getPersistedBalance(state.pgContainer, state.primaryOrgId, discreteSku, whPrimaryCode);
    expect(persisted).toEqual({ onHand: 25, reserved: 0, available: 25 });

    // 4. Return to Catalog -> Edit modal locks baseUom & allowFractional, update name persists; Deactivate shows 409 conflict modal
    await sidebarLink(page, 'Catalog').click();
    await expect(page).toHaveURL(/\/app\/products/);

    const boltRowAfter = page.locator('tbody tr', { hasText: discreteSku });
    await boltRowAfter.locator('button[title="Edit Product"]').click();
    dialog = page.getByRole('dialog');
    await expect(
      dialog.getByText(/Base UOM and fractional quantity mode are locked because this SKU already has usage history/i),
    ).toBeVisible();
    await expect(dialog.getByLabel('Base Unit of Measure (UOM)')).toBeDisabled();
    await expect(dialog.getByLabel(/Allow fractional decimal quantities/i)).toBeDisabled();

    await dialog.getByLabel('Reorder Threshold (Optional)').fill('8');
    const [updRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/products/') && r.request().method() === 'PUT'),
      dialog.getByRole('button', { name: 'Save Changes' }).click(),
    ]);
    expect(updRes.status()).toBe(200);
    await expect(boltRowAfter).toContainText('8 PCS');

    // Attempt deactivating SKU with active stock -> 409 Conflict modal with action link to Inventory
    await boltRowAfter.locator('button[title="Deactivate Product"]').click();
    dialog = page.getByRole('dialog');
    const [deactConflictRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/products/') && r.request().method() === 'DELETE'),
      dialog.getByRole('button', { name: 'Deactivate' }).click(),
    ]);
    expect(deactConflictRes.status()).toBe(409);

    const conflictDialog = page.getByRole('dialog', { name: /Cannot Deactivate Product/i });
    await expect(conflictDialog).toBeVisible();
    await expect(conflictDialog).toContainText('25 PCS');
    await conflictDialog.getByRole('link', { name: 'Inspect Inventory Balances' }).click();
    await expect(page).toHaveURL(/\/app\/inventory/);

    diag.assertClean();
  });
});
