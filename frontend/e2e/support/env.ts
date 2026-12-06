import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export interface E2ERunState {
  runId: string;
  baseUrl: string;
  pgContainer: string;
  primaryOrgId: string;
  primaryOrgName: string;
  primaryOrgCurrency: string;
  primaryOrgTimezone: string;
  secondaryOrgId: string;
  secondaryOrgName: string;
  users: {
    admin: { id: string; email: string; password: string };
    viewer: { id: string; email: string; password: string };
    operator: { id: string; email: string; password: string };
    manager: { id: string; email: string; password: string };
    tenantBAdmin: { id: string; email: string; password: string };
  };
}

const supportDir = path.dirname(fileURLToPath(import.meta.url));
export const FRONTEND_ROOT = path.resolve(supportDir, '..', '..');
export const REPO_ROOT = path.resolve(FRONTEND_ROOT, '..');
export const RUNTIME_DIR = path.join(FRONTEND_ROOT, '.e2e-runtime');
export const STATE_FILE = path.join(RUNTIME_DIR, 'state.json');

export function loadEnvFile(envPath: string): Record<string, string> {
  const parsed: Record<string, string> = {};
  if (!fs.existsSync(envPath)) {
    return parsed;
  }
  const lines = fs.readFileSync(envPath, 'utf8').split(/\r?\n/);
  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line || line.startsWith('#')) continue;
    const eqIndex = line.indexOf('=');
    if (eqIndex <= 0) continue;
    const key = line.slice(0, eqIndex).trim();
    let value = line.slice(eqIndex + 1).trim();
    if (
      (value.startsWith('"') && value.endsWith('"')) ||
      (value.startsWith("'") && value.endsWith("'"))
    ) {
      value = value.slice(1, -1);
    }
    parsed[key] = value;
  }
  return parsed;
}

const ALLOWED_E2E_PG_CONTAINERS = new Set(['stockguard-e2e-postgres']);

export function resolveBaseUrl(): string {
  const baseUrl = (process.env.E2E_BASE_URL || 'https://localhost:8444').replace(/\/+$/, '');
  const parsed = new URL(baseUrl);
  const isStandardProdPort =
    (parsed.protocol === 'https:' && (parsed.port === '' || parsed.port === '443')) ||
    (parsed.protocol === 'http:' && (parsed.port === '' || parsed.port === '80'));
  if (
    parsed.hostname === 'app.stockguard.com' ||
    parsed.hostname === 'stockguard.com' ||
    ((parsed.hostname === 'localhost' || parsed.hostname === '127.0.0.1') && isStandardProdPort)
  ) {
    throw new Error(`Refusing E2E execution against forbidden non-disposable target URL: ${baseUrl}`);
  }
  return baseUrl;
}

export function assertAllowedPgContainer(container: string): string {
  const normalized = container.trim();
  if (normalized === 'stockguard-staging-postgres' && process.env.E2E_ALLOW_STAGING === '1') {
    return normalized;
  }
  if (!ALLOWED_E2E_PG_CONTAINERS.has(normalized)) {
    throw new Error(
      `Refusing E2E DB execution against non-allowlisted container "${normalized}". ` +
        'Only disposable container "stockguard-e2e-postgres" is allowed by default ' +
        '(or "stockguard-staging-postgres" with E2E_ALLOW_STAGING=1).',
    );
  }
  return normalized;
}

export function resolvePgContainer(): string {
  return assertAllowedPgContainer(process.env.E2E_PG_CONTAINER || 'stockguard-e2e-postgres');
}

export function resolveBootstrapAdmin(): { email: string; password: string; orgName: string } {
  const envFile = process.env.E2E_ENV_FILE
    ? path.resolve(REPO_ROOT, process.env.E2E_ENV_FILE)
    : path.join(REPO_ROOT, '.env.e2e');
  const fileEnv = loadEnvFile(envFile);

  const email =
    process.env.STOCKGUARD_BOOTSTRAP_ADMIN_EMAIL ||
    fileEnv.STOCKGUARD_BOOTSTRAP_ADMIN_EMAIL ||
    'admin@stockguard-e2e.local';
  const password =
    process.env.STOCKGUARD_BOOTSTRAP_ADMIN_PASSWORD || fileEnv.STOCKGUARD_BOOTSTRAP_ADMIN_PASSWORD || '';
  const orgName =
    process.env.STOCKGUARD_BOOTSTRAP_ORG_NAME ||
    fileEnv.STOCKGUARD_BOOTSTRAP_ORG_NAME ||
    'StockGuard E2E Primary';

  if (!password) {
    throw new Error(
      'Missing STOCKGUARD_BOOTSTRAP_ADMIN_PASSWORD. Set it in environment or gitignored .env.e2e before running Playwright.',
    );
  }

  return { email, password, orgName };
}

export function readRunState(): E2ERunState {
  if (!fs.existsSync(STATE_FILE)) {
    throw new Error(`E2E run state file not found at ${STATE_FILE}. Ensure globalSetup executed successfully.`);
  }
  return JSON.parse(fs.readFileSync(STATE_FILE, 'utf8')) as E2ERunState;
}
