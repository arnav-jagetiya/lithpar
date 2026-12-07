import { expect, test } from '@playwright/test';
import { readRunState } from './support/env.ts';
import { resetOrgLocalization } from './support/db-helper.ts';
import { attachDiagnostics, loginViaUi, logoutViaUi, sidebarLink } from './support/ui-helpers.ts';

test.describe('Authentication, Session Security & Tenant Localization', () => {
  test('landing page renders WebGL twin and preserves canvas across Light/Dark theme switch', async ({
    page,
  }) => {
    const diag = attachDiagnostics(page);

    await page.goto('/');
    await expect(page).toHaveTitle(/LITHPAR.*Living Warehouse/i);

    const canvas = page.locator('canvas').first();
    await expect(canvas).toBeVisible();

    const themeTrayTrigger = page.getByTestId('theme-tray-trigger');
    await expect(themeTrayTrigger).toBeVisible();

    await themeTrayTrigger.click();
    await page.getByRole('menuitemradio', { name: /Warm Mineral \(Light\)/i }).click();
    await expect(page.locator('html')).not.toHaveClass(/\bdark\b/);
    await expect(canvas).toBeVisible();

    await themeTrayTrigger.click();
    await page.getByRole('menuitemradio', { name: /Midnight Mineral \(Dark\)/i }).click();
    await expect(page.locator('html')).toHaveClass(/\bdark\b/);
    await expect(canvas).toBeVisible();

    diag.assertClean();
  });

  test('rejects invalid credentials, blocks disabled public demo login and self-service registration', async ({
    page,
  }) => {
    const diag = attachDiagnostics(page);
    const state = readRunState();

    // Unauthenticated /app/dashboard redirects to /login
    await page.goto('/app/dashboard');
    await expect(page).toHaveURL(/\/login/);

    // Keyboard navigation on ThemeTray in real Chromium: Escape -> trigger, Tab -> next control, Shift+Tab -> previous control
    const loginTrigger = page.getByTestId('theme-tray-trigger');
    await loginTrigger.focus();
    await page.keyboard.press('ArrowDown');
    await expect(page.getByRole('menu')).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(page.getByRole('menu')).toBeHidden();
    await expect(loginTrigger).toBeFocused();

    await page.keyboard.press('ArrowDown');
    await expect(page.getByRole('menu')).toBeVisible();
    await page.keyboard.press('Tab');
    await expect(page.getByRole('menu')).toBeHidden();
    await expect(page.getByRole('button', { name: /explore as demo visitor/i })).toBeFocused();

    await loginTrigger.click();
    await expect(page.getByRole('menu')).toBeVisible();
    await page.keyboard.press('Shift+Tab');
    await expect(page.getByRole('menu')).toBeHidden();
    await expect(page.getByRole('link', { name: /back to platform overview/i })).toBeFocused();

    // Invalid password displays explicit error alert
    await page.locator('input[type="email"]').fill(state.users.admin.email);
    await page.locator('input[type="password"]').fill('Invalid-E2E-Password-999!');
    await page.locator('button[type="submit"]').click();
    const loginErr = page.getByTestId('login-error');
    await expect(loginErr).toBeVisible();
    await expect(loginErr).not.toBeEmpty();

    // Public demo visitor login must be rejected (403) when disabled
    await page.goto('/login?demo=true');
    await expect(page).toHaveURL(/\/login/);
    await expect(page.getByTestId('login-error')).toBeVisible();

    // Public self-service registration must return 403 Forbidden
    const regRes = await page.request.post('/api/auth/register', {
      headers: { 'X-StockGuard-CSRF': '1', 'Content-Type': 'application/json' },
      data: {
        fullName: 'Blocked Self Signup',
        email: `blocked-${state.runId}@stockguard-e2e.local`,
        password: 'StrongPassword123!',
        organizationName: 'Unauthorized Org',
      },
    });
    expect(regRes.status()).toBe(403);

    diag.assertClean();
  });

  test('authenticates admin, restores session across reload, persists org currency/timezone, and revokes on logout', async ({
    page,
  }) => {
    const diag = attachDiagnostics(page);
    const state = readRunState();

    try {
      await loginViaUi(page, state.users.admin.email, state.users.admin.password);
      await expect(page).toHaveURL(/\/app\/dashboard/);

      // Reload verifies HttpOnly refresh cookie rotation + in-memory token restoration
      await page.reload();
      await expect(page).toHaveURL(/\/app\/dashboard/);

      // Navigate to Access & Team and wait for initial settings hydration before mutating form
      const [settingsLoadRes] = await Promise.all([
        page.waitForResponse(
          (r) =>
            r.url().includes('/api/organizations/current/settings') &&
            r.request().method() === 'GET',
        ),
        sidebarLink(page, 'Access & Team').click(),
      ]);
      expect(settingsLoadRes.status()).toBe(200);
      await expect(page).toHaveURL(/\/app\/team/);
      await expect(
        page.getByRole('main').getByText(`${state.primaryOrgCurrency} · ${state.primaryOrgTimezone}`),
      ).toBeVisible();

      await page.getByLabel('Default Currency').selectOption('EUR');
      await page.getByLabel('Display Timezone').selectOption('UTC');

      const [patchRes] = await Promise.all([
        page.waitForResponse(
          (r) =>
            r.url().includes('/api/organizations/current/settings') &&
            r.request().method() === 'PATCH',
        ),
        page.getByRole('button', { name: 'Save Localization Settings' }).click(),
      ]);
      expect(patchRes.status()).toBe(200);
      await expect(page.getByRole('main').getByText('EUR · UTC')).toBeVisible();

      // Verify persistence across full page reload
      await page.reload();
      await expect(page.getByLabel('Default Currency')).toHaveValue('EUR');
      await expect(page.getByLabel('Display Timezone')).toHaveValue('UTC');
      await expect(page.getByRole('main').getByText('EUR · UTC')).toBeVisible();

      // Verify logout revokes refresh session and blocks protected route
      await logoutViaUi(page);
      await expect(page).toHaveURL(/\/login/);

      await page.goto('/app/products');
      await expect(page).toHaveURL(/\/login/);

      diag.assertClean();
    } finally {
      resetOrgLocalization(
        state.pgContainer,
        state.primaryOrgId,
        state.primaryOrgCurrency,
        state.primaryOrgTimezone,
      );
    }
  });
});
