import crypto from 'node:crypto';
import fs from 'node:fs';
import https from 'node:https';
import {
  RUNTIME_DIR,
  STATE_FILE,
  resolveBaseUrl,
  resolveBootstrapAdmin,
} from './support/env.ts';
import { provisionRunFixtures, teardownRunFixtures } from './support/db-helper.ts';

async function waitForTargetReady(baseUrl: string): Promise<void> {
  const agent = new https.Agent({ rejectUnauthorized: false });
  const deadline = Date.now() + 60_000;
  let lastError = 'unknown';

  while (Date.now() < deadline) {
    try {
      const ok = await new Promise<boolean>((resolve) => {
        const req = https.request(
          `${baseUrl}/login`,
          { method: 'GET', agent, timeout: 4000 },
          (res) => {
            res.resume();
            resolve((res.statusCode ?? 0) >= 200 && (res.statusCode ?? 0) < 400);
          },
        );
        req.on('error', (err) => {
          lastError = err.message;
          resolve(false);
        });
        req.on('timeout', () => {
          lastError = 'timeout';
          req.destroy();
          resolve(false);
        });
        req.end();
      });

      // Also probe backend API auth endpoint through Nginx proxy
      if (ok) {
        const apiReady = await new Promise<boolean>((resolve) => {
          const req = https.request(
            `${baseUrl}/api/auth/me`,
            { method: 'GET', agent, timeout: 4000 },
            (res) => {
              res.resume();
              // 401/403 means backend Spring Boot security filter chain is up and routing behind Nginx
              resolve(res.statusCode === 401 || res.statusCode === 403 || res.statusCode === 200);
            },
          );
          req.on('error', (err) => {
            lastError = err.message;
            resolve(false);
          });
          req.end();
        });
        if (apiReady) return;
      }
    } catch (err) {
      lastError = err instanceof Error ? err.message : String(err);
    }
    await new Promise((r) => setTimeout(r, 1000));
  }

  throw new Error(`Timed out waiting for StockGuard E2E target at ${baseUrl}. Last error: ${lastError}`);
}

export default async function globalSetup(): Promise<void> {
  const baseUrl = resolveBaseUrl();
  const { email, password, orgName } = resolveBootstrapAdmin();
  const runId = `${Date.now().toString(36).toUpperCase()}${crypto.randomBytes(2).toString('hex').toUpperCase()}`;

  await waitForTargetReady(baseUrl);

  const state = provisionRunFixtures({
    runId,
    baseUrl,
    adminEmail: email,
    adminPassword: password,
    primaryOrgName: orgName,
  });

  try {
    fs.mkdirSync(RUNTIME_DIR, { recursive: true });
    fs.writeFileSync(STATE_FILE, JSON.stringify(state, null, 2), { mode: 0o600 });
  } catch (err) {
    try {
      teardownRunFixtures(state);
    } catch {
      // Best-effort cleanup of newly provisioned DB rows; runner `down -v` also reclaims E2E state.
    }
    fs.rmSync(STATE_FILE, { force: true });
    throw err;
  }
}
