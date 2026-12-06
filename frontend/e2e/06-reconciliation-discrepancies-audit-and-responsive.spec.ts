import crypto from 'node:crypto';
import { expect, test } from '@playwright/test';
import { readRunState } from './support/env.ts';
import {
  createProductViaApi,
  createWarehouseViaApi,
  loginAdminApi,
  receiveStockViaApi,
} from './support/api-seed.ts';
import {
  expireActiveReservationForOrder,
  injectBalanceMismatch,
} from './support/db-helper.ts';
import { attachDiagnostics, loginViaUi, sidebarLink } from './support/ui-helpers.ts';

test.describe('Reconciliation, Audit Trail, Dashboard & Responsive Accessibility', () => {
  test('detects balance-vs-ledger drift via Trigger Sweep, triages OPEN -> INVESTIGATING -> RESOLVED, and verifies Audit Trail & Dashboard', async ({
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

    const sku = `E2E-${state.runId}-RECON`;
    const whCode = `E2E-${state.runId}-RC`.slice(0, 20);
    const prod = await createProductViaApi(page, token, state.primaryOrgId, {
      sku,
      name: `Sensor Probe ${state.runId}`,
      baseUom: 'UNIT',
      allowFractional: false,
      reorderThreshold: '25',
    });
    const wh = await createWarehouseViaApi(page, token, state.primaryOrgId, {
      code: whCode,
      name: `E2E Audit Facility ${state.runId}`,
      priority: 1,
    });
    await receiveStockViaApi(page, token, state.primaryOrgId, {
      productId: prod.id,
      warehouseId: wh.id,
      quantity: '10',
      notes: `RECON-INIT-${state.runId}`,
    });

    // Inject balance drift (+3 units without ledger entry) so real MVCC sweep detects DELTA_MISMATCH (13 vs 10)
    const drifted = injectBalanceMismatch(state.pgContainer, state.primaryOrgId, sku, whCode, '3');
    expect(drifted.onHand).toBe('13');

    await loginViaUi(page, state.users.admin.email, state.users.admin.password);
    await sidebarLink(page, 'Reconciliation').click();
    await expect(page).toHaveURL(/\/app\/reconciliation/);

    // Trigger Sweep via modal confirmation
    await page.getByTestId('trigger-sweep-btn').click();
    const confirmDialog = page.getByRole('dialog');
    const [sweepRes] = await Promise.all([
      page.waitForResponse(
        (r) => r.url().includes('/api/inventory/reconciliation/trigger') && r.request().method() === 'POST',
      ),
      confirmDialog.getByRole('button', { name: 'Execute Sweep' }).click(),
    ]);
    expect(sweepRes.status()).toBe(200);

    const discRow = page.locator('tbody tr', { hasText: sku });
    await expect(discRow).toBeVisible();
    await expect(discRow).toContainText('DELTA_MISMATCH');
    await expect(discRow).toContainText('OPEN');

    // Triage OPEN -> INVESTIGATING
    await discRow.getByRole('button', { name: 'Triage' }).click();
    let triageDialog = page.getByRole('dialog');
    await triageDialog.getByLabel('Transition Lifecycle Status').selectOption('INVESTIGATING');
    await triageDialog.getByLabel('Assign Operator').selectOption(state.users.admin.id);
    await triageDialog.getByLabel('Investigation Notes').fill(`Checking bin count ${state.runId}`);
    const [invRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/inventory/reconciliation/discrepancies/') && r.request().method() === 'PATCH'),
      triageDialog.getByRole('button', { name: 'Save Triage Decision' }).click(),
    ]);
    expect(invRes.status()).toBe(200);

    // Filter INVESTIGATING and Resolve with mandatory reason
    await page.getByLabel('Filter by Discrepancy Status').selectOption('INVESTIGATING');
    const invRow = page.locator('tbody tr', { hasText: sku });
    await expect(invRow).toContainText('INVESTIGATING');

    await invRow.getByRole('button', { name: 'Inspect' }).click();
    triageDialog = page.getByRole('dialog');
    await triageDialog.getByLabel('Transition Lifecycle Status').selectOption('RESOLVED');
    await triageDialog
      .getByLabel('Mandatory Resolution / Rejection Reason')
      .fill(`Resolved during E2E reconciliation verification ${state.runId}`);
    const [resolveRes] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/inventory/reconciliation/discrepancies/') && r.request().method() === 'PATCH'),
      triageDialog.getByRole('button', { name: 'Save Triage Decision' }).click(),
    ]);
    expect(resolveRes.status()).toBe(200);
    const resolvedDiscrepancy = (await resolveRes.json()) as { id: string; status: string };
    expect(resolvedDiscrepancy.status).toBe('RESOLVED');

    // Confirm discrepancy appears in RESOLVED filter after reload
    await page.reload();
    await page.getByLabel('Filter by Discrepancy Status').selectOption('RESOLVED');
    await expect(page.locator('tbody tr', { hasText: sku })).toContainText('RESOLVED');

    // Verify Immutable Audit Trail captured this exact discrepancy resolution event and Inspect modal meets ARIA semantics
    await sidebarLink(page, 'Audit Trail').click();
    await expect(page).toHaveURL(/\/app\/audit-logs/);
    await page.getByLabel('Filter by entity ID').fill(resolvedDiscrepancy.id);
    const [auditFilterRes] = await Promise.all([
      page.waitForResponse(
        (r) =>
          r.url().includes('/api/audit-logs') &&
          r.url().includes(resolvedDiscrepancy.id) &&
          r.request().method() === 'GET',
      ),
      page.getByRole('button', { name: 'Apply Filter' }).click(),
    ]);
    expect(auditFilterRes.status()).toBe(200);

    const resolvedAuditRow = page.locator('tbody tr', { hasText: 'DISCREPANCY_RESOLVED' }).first();
    await expect(resolvedAuditRow).toBeVisible();
    await expect(resolvedAuditRow).toContainText('RECONCILIATION_DISCREPANCY');
    await resolvedAuditRow.getByRole('button', { name: /Inspect|View/i }).click();
    const auditModal = page.getByRole('dialog');
    await expect(auditModal).toHaveAttribute('aria-modal', 'true');
    await expect(auditModal).toContainText(resolvedDiscrepancy.id);
    await expect(auditModal).toContainText('DISCREPANCY_RESOLVED');
    await expect(auditModal).toContainText('DELTA_MISMATCH');
    await expect(auditModal).toContainText(prod.id);
    await expect(auditModal).toContainText(`Resolved during E2E reconciliation verification ${state.runId}`);
    await page.keyboard.press('Escape');
    await expect(auditModal).toHaveCount(0);

    // Ensure at least one persisted EXPIRED order exists (self-contained even if spec 06 runs standalone),
    // then verify Dashboard Operational Overview reflects the exact live EXPIRED pipeline count.
    const expOrderRes = await page.request.post('/api/orders', {
      headers: {
        Authorization: `Bearer ${token}`,
        'X-Organization-Id': state.primaryOrgId,
        'X-StockGuard-CSRF': '1',
        'Idempotency-Key': crypto.randomUUID(),
        'Content-Type': 'application/json',
      },
      data: {
        customerReference: `CUST-${state.runId}-DASH-EXP`,
        items: [{ productId: prod.id, quantity: '1', unitPrice: '10.00' }],
      },
    });
    expect(expOrderRes.status()).toBe(201);
    const expOrder = (await expOrderRes.json()) as { id: string };

    const reserveRes = await page.request.post(`/api/orders/${expOrder.id}/reserve`, {
      headers: {
        Authorization: `Bearer ${token}`,
        'X-Organization-Id': state.primaryOrgId,
        'X-StockGuard-CSRF': '1',
        'Idempotency-Key': crypto.randomUUID(),
      },
    });
    expect(reserveRes.status()).toBe(200);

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

    const preDashSummaryRes = await page.request.get('/api/dashboard/summary', {
      headers: {
        Authorization: `Bearer ${token}`,
        'X-Organization-Id': state.primaryOrgId,
      },
    });
    expect(preDashSummaryRes.status()).toBe(200);
    const preDashSummary = (await preDashSummaryRes.json()) as {
      orders?: { expiredCount?: number };
    };
    const expectedExpiredCount = preDashSummary.orders?.expiredCount ?? 0;
    expect(expectedExpiredCount).toBeGreaterThanOrEqual(1);

    const [dashSummaryRes] = await Promise.all([
      page.waitForResponse(
        (r) => r.url().includes('/api/dashboard/summary') && r.request().method() === 'GET',
      ),
      sidebarLink(page, 'Overview').click(),
    ]);
    expect(dashSummaryRes.status()).toBe(200);
    await expect(page).toHaveURL(/\/app\/dashboard/);

    const expiredPipelineCard = page.locator('div.rounded-xl', { hasText: 'TERMINAL · EXPIRED' });
    await expect(expiredPipelineCard).toBeVisible();
    await expect(expiredPipelineCard.locator('p.text-2xl')).toHaveText(String(expectedExpiredCount));

    diag.assertClean();
  });

  test('verifies responsive desktop/tablet/mobile layouts, navigation drawer keyboard/ARIA, and zero horizontal overflow', async ({
    page,
  }) => {
    const diag = attachDiagnostics(page);
    const state = readRunState();

    await loginViaUi(page, state.users.admin.email, state.users.admin.password);

    // Desktop 1440x900
    await page.setViewportSize({ width: 1440, height: 900 });
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    const desktopOverflow = await page.evaluate(
      () => document.documentElement.scrollWidth > window.innerWidth + 2,
    );
    expect(desktopOverflow).toBe(false);

    // Tablet 768x1024
    await page.setViewportSize({ width: 768, height: 1024 });
    await page.goto('/app/orders');
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    const tabletOverflow = await page.evaluate(
      () => document.documentElement.scrollWidth > window.innerWidth + 2,
    );
    expect(tabletOverflow).toBe(false);

    // Mobile 390x844 drawer accessibility + no horizontal overflow on dashboard
    await page.setViewportSize({ width: 390, height: 844 });
    await page.goto('/app/dashboard');
    const menuBtn = page.getByRole('button', { name: 'Open navigation menu' });
    await expect(menuBtn).toBeVisible();
    await menuBtn.click();

    const mobileAside = page.locator('div.lg\\:hidden aside');
    await expect(mobileAside).toBeVisible();
    await expect(mobileAside.getByRole('link', { name: 'Catalog', exact: true })).toBeVisible();
    await mobileAside.locator('button').first().click();
    await expect(mobileAside).toHaveCount(0);

    const mobileOverflow = await page.evaluate(
      () => document.documentElement.scrollWidth > window.innerWidth + 2,
    );
    expect(mobileOverflow).toBe(false);

    diag.assertClean();
  });
});
