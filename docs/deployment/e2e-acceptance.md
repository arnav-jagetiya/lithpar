# STOCKGUARD — M8-D Playwright End-to-End Acceptance Guide

**Document Version:** 1.0.0  
**Scope:** End-to-End Browser & Persisted Stack Acceptance (`frontend/e2e/`)

---

## 1. Architecture & Isolation Design

The M8-D Playwright suite validates real user workflows end-to-end across **Nginx TLS (`https://localhost:8444`) -> Spring Boot 4 -> PostgreSQL 16** without mocks, without relying on historical M13 data, and without mutating production or staging volumes.

- **Compose Stack (`docker-compose.e2e.yml` + `docker-compose.prod.yml`):**
  - Project namespace: `stockguard-e2e`
  - Exposed Nginx ports: `8089` (HTTP redirect) / `8444` (HTTPS TLS 1.2/1.3)
  - Isolated RFC 1918 bridge subnets: `172.26.0.0/24` (`stockguard-e2e-public`, Nginx `172.26.0.10`), `172.27.0.0/24` (`stockguard-e2e-monitoring`, `internal: true`, App management `172.27.0.10`), `stockguard-e2e-app-db` (`internal: true`)
  - Disposable PostgreSQL volume: `stockguard-e2e-postgres-data` (destroyed via `down -v`)
  - Fast background reservation expiration sweep: `STOCKGUARD_RESERVATION_EXPIRATION_FIXED_DELAY_MS=2000`
  - Security parity preserved: `STOCKGUARD_REGISTRATION_ENABLED=false`, `STOCKGUARD_PUBLIC_DEMO_ENABLED=false`
- **Playwright Config (`frontend/playwright.config.ts`) & DB Safety Guard (`frontend/e2e/support/env.ts`, `db-helper.ts`):**
  - Refuses execution against production domains (`app.stockguard.com`, `stockguard.com`) or standard `:80`/`:443` host ports.
  - Enforces a **strict allowlist** for PostgreSQL container execution (`stockguard-e2e-postgres` only, or `stockguard-staging-postgres` strictly when `E2E_ALLOW_STAGING=1`), rejecting production (`stockguard-postgres`) and unknown container names inside both `resolvePgContainer()` and `runPsql()`.
  - Serializes specs (`workers: 1`) for deterministic database and tenant state isolation.
  - Captures screenshots (`only-on-failure`), Playwright traces (`retain-on-failure`), and JSON/HTML reports under gitignored `frontend/test-results/` and `frontend/playwright-report/`.
  - Auto-selects local Chrome when present or bundled Chromium in CI (`PLAYWRIGHT_CHROMIUM_USE_BUNDLED=1`).

---

## 2. Prerequisites

- Docker Engine + Docker Compose v2 with built images (`stockguard/backend:latest`, `stockguard/frontend:latest`), or omit `-NoBuild`/`--no-build` so `scripts/run-e2e.*` builds them.
- Node.js 22+ / `npm ci` installed in `frontend/` (`@playwright/test` devDependency).
- Local Chrome/Chromium and OpenSSL (for generating ephemeral gitignored TLS certs into `nginx/ssl-e2e/`).

---

## 3. Execution Commands

### Disposable End-to-End Run (Recommended)

Windows PowerShell:
```powershell
.\scripts\run-e2e.ps1 -NoBuild
```

Linux / macOS / CI Bash:
```bash
./scripts/run-e2e.sh --no-build
```

What the runner does:
1. Generates gitignored `.env.e2e` from `.env.e2e.example` with fresh cryptographically random credentials (if not already present).
2. Generates gitignored self-signed TLS certs in `nginx/ssl-e2e/` (if not already present).
3. Boots `stockguard-e2e` cleanly and waits for all 5 services (`postgres`, `app`, `nginx`, `prometheus`, `alertmanager`) to report healthy.
4. Runs `npx playwright test --config=playwright.config.ts` (`10` specs across `6` test files).
5. Always tears down containers, networks, and ephemeral volumes (`docker compose -p stockguard-e2e ... down -v --remove-orphans`) unless `-KeepStack` / `--keep-stack` is passed, propagating Playwright's exit code.

### Running Typecheck & Individual Specs Against a Kept Stack

```powershell
cd frontend
npm run typecheck:e2e
npx playwright test e2e/05-orders-reservations-and-expiration.spec.ts --config=playwright.config.ts
```

---

## 4. Test Lifecycle & Cleanup

- `frontend/e2e/global-setup.ts`: Waits for `/login` & `/api/auth/me`, provisions run-scoped ephemeral `VIEWER`, `OPERATOR`, `MANAGER`, and `Org B ADMIN` actors plus a secondary tenant organization (`E2E Beta Corp <runId>`) via PostgreSQL `pgcrypto` BCrypt hashing, and stores ephemeral run state in gitignored `frontend/.e2e-runtime/state.json` (`0600`). If writing `state.json` fails after DB provisioning, it immediately invokes `teardownRunFixtures(state)` before failing so orphaned active test users/sessions are cleaned up alongside the runner's `down -v` guarantee.
- Every test uses `RUN_ID`-scoped SKUs, warehouse codes, transfers, and order references.
- `frontend/e2e/global-teardown.ts`: Restores initial primary org localization, revokes ephemeral user sessions, deactivates synthetic E2E users/memberships (append-only `inventory_ledger_entries` and `audit_logs` remain immutable per PostgreSQL V2 triggers until `down -v`), and deletes `.e2e-runtime/state.json`.

---

## 5. Coverage Matrix & Known Limitations

- **Covered Workflows (`10` tests across `6` files):**
  - `01-auth-session-and-localization.spec.ts`: Landing WebGL/theme switch; invalid login rejection + disabled public demo (`403`) & self-registration (`403`); admin login, reload refresh-cookie session persistence, org currency/timezone update & reload persistence, and logout revocation.
  - `02-rbac-and-tenant-isolation.spec.ts`: `VIEWER` sidebar suppression & zero `/api/audit-logs` calls on direct `/app/audit-logs` URL access; `VIEWER`/`OPERATOR`/`MANAGER` API RBAC checks; `OrgSwitcher` multi-tenant catalog isolation; cross-tenant `X-Organization-Id` spoofing rejection (`403`).
  - `03-catalog-and-warehouse-lifecycle.spec.ts`: Discrete (`PCS`) and fractional (`KG`) SKU & warehouse creation; warehouse/product deactivate/reactivate; `hasUsageHistory` UOM/fractional locking in Update Product modal; `409` deactivation conflict remediation modal linking to `/app/inventory`.
  - `04-inventory-ledger-and-transfers.spec.ts`: Client discrete validation blocking fractional input; fractional opening balance (`12.5`), receipt (`+7.5`), negative adjustment (`-2.25`), double-entry Transaction Ledger verification; atomic inter-warehouse transfer (`5.25 KG`) with PostgreSQL persistence & UI conservation (`12.5 + 5.25 = 17.75 KG`).
  - `05-orders-reservations-and-expiration.spec.ts`: Deprecated `FULFILLING` absent / `EXPIRED` present; fractional split multi-warehouse allocation (`10 M` + `2.5 M`); manual release (`RELEASED`) + ATP restoration + `Re-Reserve Stock` + `Confirm` + `Fulfill` balance deduction; live `ReservationExpirationWorker` expiry -> `EXPIRED` + ATP restoration.
  - `06-reconciliation-discrepancies-audit-and-responsive.spec.ts`: Balance-vs-ledger mismatch detection via UI **Trigger Sweep Now**; optimistic-locked triage (`OPEN` -> `INVESTIGATING` with operator assignment -> `RESOLVED` with mandatory reason); Audit Trail inspect modal ARIA & Escape handling; Dashboard overview; desktop (`1440x900`), tablet (`768x1024`), and mobile (`390x844`) drawer navigation with zero horizontal overflow.
- **Limitations / Scope Boundaries:**
  - `scripts/generate-dev-certs.*` uses self-signed TLS; Playwright sets `ignoreHTTPSErrors: true`.
  - Live `STOCKGUARD_PUBLIC_DEMO_ENABLED=true` interactive demo-mode browsing is covered by backend/Vitest tests; staging/E2E runs keep demo mode disabled (`false`) and explicitly verify its `403` security enforcement.
  - Historical Puppeteer scripts (`frontend/scripts/m13-browser-acceptance.mjs`, `run-acceptance.mjs`) remain untouched for reference, superseded for R1A acceptance by `frontend/e2e/`.
  - `ALERTMANAGER_*_WEBHOOK_URL` in `.env.e2e.example` points to `*.invalid` placeholders (real Alertmanager routing was verified separately in M8-B/C).

---

## 6. Credential Hygiene, Failure Traces & Future Blocking CI Job

### Disposable Credentials & Failure Trace Review

- Playwright records `trace: 'retain-on-failure'` and `screenshot: 'only-on-failure'`, meaning authentication specs (`01`, `02`) can record login form inputs and `/api/auth/login` request payloads inside `trace.zip` when a failure occurs.
- By design, M8-D keeps every secret strictly disposable: `.env.e2e` bootstrap admin passwords are generated per environment by `scripts/run-e2e.*`, and `VIEWER`/`OPERATOR`/`MANAGER`/`Org B ADMIN` credentials are randomly generated per `runId` against an isolated ephemeral `stockguard-e2e-postgres` volume destroyed by `down -v`.
- `frontend/test-results/`, `frontend/playwright-report/`, `frontend/.e2e-runtime/`, `.env.e2e`, and `nginx/ssl-e2e/` remain strictly gitignored (`frontend/.gitignore` and `.gitignore`).
- M8-D intentionally avoids adding CI artifact uploads (`actions/upload-artifact`) for `trace.zip` so disposable auth payloads or cookies are never exported by default; any future CI upload should remain `if: failure()`, short-retention (e.g., `1–3` days), and restricted to private repository runners.

### Proposed Future Blocking CI E2E Job (Design Note)

`.github/workflows/ci.yml` currently validates `npm run typecheck:e2e`, `docker-compose.prod.yml`, `docker-compose.staging.yml`, and `docker-compose.e2e.yml` without booting the 5-container stack or uploading Playwright artifacts. When ready to promote full-stack browser acceptance to a release/PR gate:

- **Job topology:** Add an `e2e-acceptance` job with `needs: [backend, frontend]` after Docker images (`stockguard/backend:latest`, `stockguard/frontend:latest`) are built or loaded via `docker/build-push-action` (`load: true`).
- **Browser & execution:** Run `PLAYWRIGHT_CHROMIUM_USE_BUNDLED=1 npx playwright install --with-deps chromium` inside `frontend/`, generate fresh ephemeral `.env.e2e` credentials, and execute `./scripts/run-e2e.sh --no-build`.
- **Trade-offs:** Adds ~3–4 minutes per CI workflow (image export/import + PostgreSQL cold-start + 10 sequential specs), so gating pull requests targeting `main` / release tags rather than every feature-branch push keeps developer iteration fast.
