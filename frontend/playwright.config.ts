import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { defineConfig } from '@playwright/test';

const dirname = path.dirname(fileURLToPath(import.meta.url));
const defaultBaseUrl = 'https://localhost:8444';
const baseUrl = (process.env.E2E_BASE_URL || defaultBaseUrl).replace(/\/+$/, '');

// Fail closed against accidental production targeting.
const parsedTarget = new URL(baseUrl);
const forbiddenHosts = new Set(['app.stockguard.com', 'stockguard.com', 'app.lithpar.com', 'lithpar.com']);
const isStandardProdPort =
  (parsedTarget.protocol === 'https:' && (parsedTarget.port === '' || parsedTarget.port === '443')) ||
  (parsedTarget.protocol === 'http:' && (parsedTarget.port === '' || parsedTarget.port === '80'));
if (forbiddenHosts.has(parsedTarget.hostname) || (parsedTarget.hostname === 'localhost' && isStandardProdPort)) {
  throw new Error(
    `Refusing to run M8-D E2E suite against non-disposable target URL "${baseUrl}". ` +
      'Use disposable E2E stack (https://localhost:8444) or isolated staging (https://localhost:8443).',
  );
}

function resolveBrowserLaunch(): { channel?: 'chrome'; executablePath?: string } {
  if (process.env.E2E_CHROME_PATH && fs.existsSync(process.env.E2E_CHROME_PATH)) {
    return { executablePath: process.env.E2E_CHROME_PATH };
  }
  if (process.env.PLAYWRIGHT_CHROMIUM_USE_BUNDLED === '1') {
    return {};
  }
  const systemChromeCandidates = [
    'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe',
    '/usr/bin/google-chrome',
    '/usr/bin/google-chrome-stable',
  ];
  for (const candidate of systemChromeCandidates) {
    if (fs.existsSync(candidate)) {
      return { executablePath: candidate };
    }
  }
  return {};
}

const browserLaunch = resolveBrowserLaunch();

export default defineConfig({
  testDir: path.join(dirname, 'e2e'),
  testMatch: /.*\.spec\.ts$/,
  fullyParallel: false,
  workers: 1,
  retries: process.env.CI ? 1 : 0,
  timeout: 60_000,
  expect: {
    timeout: 12_000,
  },
  globalSetup: path.join(dirname, 'e2e', 'global-setup.ts'),
  globalTeardown: path.join(dirname, 'e2e', 'global-teardown.ts'),
  outputDir: path.join(dirname, 'test-results', 'e2e-artifacts'),
  reporter: [
    ['list'],
    ['html', { outputFolder: path.join(dirname, 'playwright-report'), open: 'never' }],
    ['json', { outputFile: path.join(dirname, 'test-results', 'e2e-results.json') }],
  ],
  use: {
    baseURL: baseUrl,
    ignoreHTTPSErrors: true,
    viewport: { width: 1440, height: 900 },
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure',
    video: process.env.E2E_VIDEO === '1' ? 'retain-on-failure' : 'off',
    actionTimeout: 12_000,
    navigationTimeout: 20_000,
    launchOptions: {
      ...browserLaunch,
      args: [
        '--no-sandbox',
        '--disable-setuid-sandbox',
        '--use-gl=angle',
        '--use-angle=swiftshader',
      ],
    },
  },
});
