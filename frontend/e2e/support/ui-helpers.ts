import { expect, type Page, type Response } from '@playwright/test';

export interface PageErrorTracker {
  consoleErrors: string[];
  pageErrors: string[];
  serverErrors: string[];
  assertClean: () => void;
}

/**
 * Attaches listeners to capture uncaught page exceptions, console errors, and HTTP 5xx responses.
 * Expected negative 401/403 security test responses are excluded from console noise.
 */
export function attachDiagnostics(page: Page): PageErrorTracker {
  const consoleErrors: string[] = [];
  const pageErrors: string[] = [];
  const serverErrors: string[] = [];

  page.on('pageerror', (err) => {
    pageErrors.push(err.message);
  });

  page.on('console', (msg) => {
    if (msg.type() !== 'error') return;
    const text = msg.text();
    if (
      text.includes('favicon') ||
      text.includes('status of 401') ||
      text.includes('status of 403') ||
      text.includes('status of 409')
    ) {
      return;
    }
    consoleErrors.push(text);
  });

  page.on('response', (res: Response) => {
    if (res.status() >= 500) {
      serverErrors.push(`HTTP ${res.status()} ${res.request().method()} ${res.url()}`);
    }
  });

  return {
    consoleErrors,
    pageErrors,
    serverErrors,
    assertClean: () => {
      expect(pageErrors, `Uncaught page errors: ${pageErrors.join(' | ')}`).toEqual([]);
      expect(consoleErrors, `Unexpected console errors: ${consoleErrors.join(' | ')}`).toEqual([]);
      expect(serverErrors, `Unexpected 5xx responses: ${serverErrors.join(' | ')}`).toEqual([]);
    },
  };
}

export function sidebarLink(page: Page, name: string) {
  return page.locator('aside').getByRole('link', { name, exact: true });
}

export async function loginViaUi(page: Page, email: string, password: string): Promise<void> {
  await page.goto('/login');
  const emailInput = page.locator('input[type="email"]');
  const passwordInput = page.locator('input[type="password"]');
  await expect(emailInput).toBeVisible();
  await emailInput.fill(email);
  await passwordInput.fill(password);

  await Promise.all([
    page.waitForURL('**/app/dashboard', { timeout: 20_000 }),
    page.locator('button[type="submit"]').click(),
  ]);
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
}

export async function logoutViaUi(page: Page): Promise<void> {
  const logoutButton = page.locator('button[title="Sign out of StockGuard session"]');
  await expect(logoutButton).toBeVisible();
  await Promise.all([
    page.waitForURL((url) => url.pathname === '/login' || url.pathname === '/'),
    logoutButton.click(),
  ]);
}

export async function apiLoginDirect(
  page: Page,
  email: string,
  password: string,
): Promise<{
  accessToken: string;
  organizations: Array<{ id: string; name: string; role: string }>;
}> {
  const res = await page.request.post('/api/auth/login', {
    headers: { 'X-StockGuard-CSRF': '1', 'Content-Type': 'application/json' },
    data: { email, password },
  });
  expect(res.status(), `Direct login failed for ${email}`).toBe(200);
  const raw = (await res.json()) as {
    accessToken: string;
    availableOrganizations?: Array<{ id: string; name: string; role: string }>;
    organizations?: Array<{ id: string; name: string; role: string }>;
  };
  return {
    accessToken: raw.accessToken,
    organizations: raw.availableOrganizations ?? raw.organizations ?? [],
  };
}
