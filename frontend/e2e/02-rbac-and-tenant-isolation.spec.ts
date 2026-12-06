import { expect, test } from '@playwright/test';
import { readRunState } from './support/env.ts';
import { apiLoginDirect, attachDiagnostics, loginViaUi, logoutViaUi, sidebarLink } from './support/ui-helpers.ts';

test.describe('RBAC Enforcement & Multi-Tenant Isolation', () => {
  test('VIEWER role hides privileged routes/controls, blocks direct /app/audit-logs URL without API leaks, and backend rejects spoofing with 403', async ({
    page,
  }) => {
    const diag = attachDiagnostics(page);
    const state = readRunState();

    const auditRequestsForViewer: string[] = [];
    page.on('request', (req) => {
      if (req.url().includes('/api/audit-logs')) {
        auditRequestsForViewer.push(`${req.method()} ${req.url()}`);
      }
    });

    await loginViaUi(page, state.users.viewer.email, state.users.viewer.password);

    // Sidebar omits Audit Trail (`audit:view`) for VIEWER
    await expect(sidebarLink(page, 'Catalog')).toBeVisible();
    await expect(sidebarLink(page, 'Audit Trail')).toHaveCount(0);

    // Direct URL navigation to /app/audit-logs must show Access Restricted and NOT mount AuditLogsPage API calls
    await page.goto('/app/audit-logs');
    await expect(page.getByRole('heading', { name: 'Access Restricted' })).toBeVisible();
    await expect(page.getByText('audit:view')).toBeVisible();
    expect(auditRequestsForViewer).toEqual([]);

    // Viewer on Products page sees zero create/edit/deactivate action buttons
    await page.goto('/app/products');
    await expect(page.getByRole('heading', { name: 'Product Catalog' })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Create Product' })).toHaveCount(0);

    // Authoritative backend RBAC checks for VIEWER & OPERATOR tokens
    const viewerAuth = await apiLoginDirect(page, state.users.viewer.email, state.users.viewer.password);
    const viewerAuditRes = await page.request.get('/api/audit-logs', {
      headers: {
        Authorization: `Bearer ${viewerAuth.accessToken}`,
        'X-Organization-Id': state.primaryOrgId,
      },
    });
    expect(viewerAuditRes.status()).toBe(403);

    const operatorAuth = await apiLoginDirect(
      page,
      state.users.operator.email,
      state.users.operator.password,
    );
    const operatorSettingsRes = await page.request.patch('/api/organizations/current/settings', {
      headers: {
        Authorization: `Bearer ${operatorAuth.accessToken}`,
        'X-Organization-Id': state.primaryOrgId,
        'X-StockGuard-CSRF': '1',
        'Content-Type': 'application/json',
      },
      data: { defaultCurrency: 'GBP', timezone: 'UTC' },
    });
    expect(operatorSettingsRes.status()).toBe(403);

    const managerAuth = await apiLoginDirect(
      page,
      state.users.manager.email,
      state.users.manager.password,
    );
    const managerAuditRes = await page.request.get('/api/audit-logs?page=0&size=5', {
      headers: {
        Authorization: `Bearer ${managerAuth.accessToken}`,
        'X-Organization-Id': state.primaryOrgId,
      },
    });
    expect(managerAuditRes.status()).toBe(200);

    diag.assertClean();
  });

  test('OrgSwitcher switches tenant context cleanly, isolates Org A products from Org B, and rejects cross-tenant X-Organization-Id spoofing', async ({
    page,
  }) => {
    const diag = attachDiagnostics(page);
    const state = readRunState();
    const isolatedSku = `E2E-${state.runId}-ISO-A`;
    const isolatedName = `Tenant Alpha Exclusive Valve ${state.runId}`;

    // 1. Log in as dual-org ADMIN (Primary Org first) and create an Org A product via UI
    await loginViaUi(page, state.users.admin.email, state.users.admin.password);
    await sidebarLink(page, 'Catalog').click();
    await expect(page).toHaveURL(/\/app\/products/);

    await page.getByRole('button', { name: 'Create Product' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByLabel('SKU Code').fill(isolatedSku);
    await dialog.getByLabel('Product Name').fill(isolatedName);

    const [createProdRes] = await Promise.all([
      page.waitForResponse(
        (r) => r.url().includes('/api/products') && r.request().method() === 'POST',
      ),
      dialog.getByRole('button', { name: 'Create Product' }).click(),
    ]);
    expect(createProdRes.status()).toBe(201);

    await expect(page.locator('tbody tr', { hasText: isolatedSku })).toBeVisible();

    // 2. Switch tenant organization via OrgSwitcher dropdown in header to Secondary Org (E2E Beta Corp)
    const switcherBtn = page.getByRole('button', { name: new RegExp(state.primaryOrgName) });
    await expect(switcherBtn).toBeVisible();
    await switcherBtn.click();

    await Promise.all([
      page.waitForResponse(
        (r) => r.url().includes('/api/auth/switch-org') && r.request().method() === 'POST',
      ),
      page.getByRole('button', { name: new RegExp(state.secondaryOrgName) }).click(),
    ]);
    await expect(page.getByRole('button', { name: new RegExp(state.secondaryOrgName) })).toBeVisible();

    // 3. Verify Org A product is completely absent inside Org B catalog view
    await expect(page.locator('tbody tr', { hasText: isolatedSku })).toHaveCount(0);

    await logoutViaUi(page);

    // 4. Verify Org-B-only Admin cannot spoof X-Organization-Id targeting Primary Org (403 Forbidden)
    const tenantBAuth = await apiLoginDirect(
      page,
      state.users.tenantBAdmin.email,
      state.users.tenantBAdmin.password,
    );
    const spoofProductsRes = await page.request.get('/api/products', {
      headers: {
        Authorization: `Bearer ${tenantBAuth.accessToken}`,
        'X-Organization-Id': state.primaryOrgId,
      },
    });
    expect(spoofProductsRes.status()).toBe(403);

    const spoofSettingsRes = await page.request.patch('/api/organizations/current/settings', {
      headers: {
        Authorization: `Bearer ${tenantBAuth.accessToken}`,
        'X-Organization-Id': state.primaryOrgId,
        'X-StockGuard-CSRF': '1',
        'Content-Type': 'application/json',
      },
      data: { defaultCurrency: 'EUR', timezone: 'UTC' },
    });
    expect(spoofSettingsRes.status()).toBe(403);

    diag.assertClean();
  });
});
