# LITHPAR — Deployment, Security & Progressive Release Strategy (M9)

- **Scope:** Stage 1 (Portfolio-Grade Deployed Product) & Stage 2 (Controlled Private Beta)
- **Status:** Operational & Architectural Baseline

---

## 1. Progressive Release Strategy

LITHPAR advances cleanly through three staged environments without premature distributed-systems complexity:

| Stage | Goal | Runtime Topology | Data & Access Model |
| :--- | :--- | :--- | :--- |
| **Stage 1: Portfolio-Grade Deployed Demo** | Live interactive demonstration with strict server-side read-only mutation safety | Single Linux VM running `docker-compose.prod.yml` (`nginx`, `stockguard-app`, `postgres`, `prometheus`, `alertmanager`) behind domain TLS | Seeded read-only demonstration visitor (`demo.visitor@stockguard.dev`) guarded by `DemoModeMutationGuardFilter`; registration disabled; fail-fast startup secrets |
| **Stage 2: Controlled Private Beta** | Invited multi-tenant pilot customers using real persisted data | Hardened single primary node (or dedicated App VM + managed PostgreSQL 16 with automated PITR + offsite encrypted `.dump`/`.sha256` storage) | `STOCKGUARD_PUBLIC_DEMO_ENABLED=false`; per-tenant provisioned admin & RBAC accounts; real Alertmanager Slack/PagerDuty webhook destinations; scheduled backup & monthly DR drills |
| **Stage 3: Public SaaS** *(Deferred)* | Horizontally scaled public multi-tenant service | Multiple `stockguard-app` replicas behind load balancer / WAF + Redis/gateway distributed rate limiting + managed HA PostgreSQL | Shared Redis/gateway throttling, self-service tenant onboarding & invitation flow (ADR-016), external secret manager, automated failover SLOs |

---

## 2. Deployment Architecture & Trade-Offs (Stages 1–2)

### Current Implemented Topology (`docker-compose.prod.yml`)
- **Frontend & Edge Gateway (`stockguard-web`):** `nginx:1.27-alpine` serves bundled static Vite assets (including self-hosted `OFL-1.1` variable fonts), enforces TLS 1.2/1.3, HSTS, CSP, `X-Frame-Options: DENY`, `client_max_body_size 1m`, and overwrites `X-Forwarded-For` with `$remote_addr` before proxying `/api/` to `stockguard-app:8080`.
- **Backend API (`stockguard-app`):** Non-root `stockguard` (UID 10001) container exposing port `8080` on internal `stockguard-public` and management port `8081` exclusively on internal `stockguard-monitoring`.
- **PostgreSQL 16 (`stockguard-postgres`):** Confined exclusively to `stockguard-app-db` (`internal: true`, zero public host ports) with strict dual roles: `stockguard_owner` (Flyway DDL only) and `stockguard_app` (runtime DML only).
- **Observability (`stockguard-prometheus` & `stockguard-alertmanager`):** Internal monitoring bridge only (`9090` and `9093` unpublished); Prometheus authenticates to `/actuator/prometheus` via HTTP Basic Auth read from Docker secret file.

### Stage 2 Recommended Evolution & Trade-Offs
1. **PostgreSQL Hosting:** Self-hosted container volume (`stockguard-postgres-data`) is ideal for Stage 1 simplicity and zero vendor lock-in; Stage 2 private beta should pair hourly local `pg_dump -Fc` snapshots with encrypted offsite object-storage uploads (or upgrade to a managed PostgreSQL 16 instance with automated WAL archiving / PITR) to eliminate single-disk RPO loss.
2. **TLS & DNS:** Put a CDN/proxy with automated ACME TLS 1.3 in front of Nginx (or mount Certbot/Let's Encrypt certificates into `nginx/ssl/` with `0600` key permissions and automated reload). Only set `STOCKGUARD_TRUSTED_PROXIES` to exact upstream gateway IPs/CIDRs.
3. **Rollback:** Tag immutable releases (`vX.Y.Z`), snapshot PostgreSQL via `scripts/backup-db.sh` prior to Flyway migrations, keep previous built backend/frontend image digests available locally, and preserve backward-compatible schema migrations (expand-and-contract) when possible.

---

## 3. Rate Limiting & Edge Security Assessment

### Defense-in-Depth Architecture
1. **Nginx Edge Layer (`frontend/nginx.conf` — Implemented):**
   - Enforces `client_max_body_size 1m` on HTTPS requests.
   - Enforces coarse IP throttling (`limit_req_status 429`) before requests reach JVM/BCrypt: `auth_login` (`30r/m`, `burst=20 nodelay`) on `/api/auth/(login|register|demo-login)` and `auth_refresh` (`60r/m`, `burst=30 nodelay`) on `/api/auth/refresh`.
   - Overwrites client-supplied `X-Forwarded-For` with `$remote_addr` (`frontend/nginx-proxy-params.conf`).
2. **Application Filter Layer (`RateLimitingFilter` — Implemented):**
   - Enforces stricter per-minute production limits (`login=5/min`, `refresh=20/min`, `demo-login=10/min` via `application-prod.yml`).
   - Fails closed against client IP spoofing: ignores `X-Forwarded-For` unless `request.getRemoteAddr()` matches explicit `STOCKGUARD_TRUSTED_PROXIES` IP or CIDR, and rejects malformed IP values back to `remoteAddr`.
3. **Multi-Replica Limitation (Architectural Gap for Stage 3):**
   - `RateLimitingFilter` stores buckets in JVM-local `ConcurrentHashMap`. Restarts clear counters, and multiple backend replicas split buckets `1/N`.
   - Nginx `limit_req` mitigates single-edge bursts, while full horizontal backend scaling (Stage 3) requires externalizing counters to Redis (e.g., Bucket4j + Redis) or terminating throttling at a managed WAF/API gateway.

---

## 4. Secrets, Backup Strategy & Operations Boundaries

### Capability Status Matrix

| Area | Implemented Today | Planned for Stage 2 Private Beta | Unverified / Deferred |
| :--- | :--- | :--- | :--- |
| **Auth, CSRF & Tenant Isolation** | 15m HS256 JWT + `HttpOnly`/`SameSite=Strict` `__Secure-` refresh rotation, reuse detection, 23-permission RBAC, org-scoped SQL predicates | Production JWT key rotation schedule (`retiring-keys`), pilot tenant onboarding runbook | Public self-service signup & email outbox (ADR-016 deferred to Stage 3) |
| **Rate Limiting & Payload Caps** | Nginx edge `limit_req` + `1 MiB` body cap + Spring `RateLimitingFilter` CIDR anti-spoofing | Account-level lockout metrics review under real pilot traffic | Distributed multi-replica Redis/gateway rate limiting |
| **Database Backup & DR** | Hardened `backup-db.*` (`pg_dump -Fc` + `.sha256`), anti-bypass `restore-db.*` (`--verify-only`, `--dr-test`, `--force`, `--single-transaction`), `verify-dr.ps1` | Cron/systemd timer hourly local backups + encrypted offsite sync (age/KMS + S3/Object Lock) + backup-failure alert rule | Multi-GB / production-scale restore timing drills (only small local synthetic datasets drilled) |
| **Monitoring & Alerting** | Actuator `:8081` on internal net, Prometheus SLI alerts, Alertmanager severity routing & `url_file` webhooks | Wire real Slack/PagerDuty Alertmanager webhook URLs, structured JSON logging sink, external HTTPS `/healthz` uptime monitor | Dedicated Grafana dashboards & automated pager escalation rehearsal |

- **Backup & Recovery Targets (Stage 2):** Target **RPO <= 1 hour** (hourly automated `backup-db.sh` + offsite encrypted upload + Object Lock / immutable bucket retention) and **RTO <= 15 minutes** (host + Compose re-provisioning + verified `restore-db.sh --force`). Because only small local datasets have been drilled via `verify-dr.ps1`, large-dataset restore timings must be benchmarked as pilot volume grows.

---

## 5. GitHub Repository Presentation Recommendations *(Manual Owner Action Only)*

Do not change repository visibility/settings autonomously; when ready for public presentation on `arnav-jagetiya/lithpar`:

- **Repository Description:** `LITHPAR — Enterprise Inventory Intelligence & Multi-Warehouse Operations Platform (Java 21, Spring Boot 4, PostgreSQL 16, React 19, Three.js). Every movement. Accounted for.`
- **Recommended Topics:** `inventory-management`, `warehouse-management`, `java`, `spring-boot`, `postgresql`, `react`, `typescript`, `threejs`, `double-entry-ledger`, `enterprise-software`
- **Homepage URL:** Public portfolio demo domain once provisioned under Stage 1 (`https://<your-domain>`), leaving placeholder URLs unset until TLS ingress is live.
- **Release Presentation:** Tag verified milestones (`v1.0.0`, `v1.1.0`) referencing [`docs/deployment/e2e-acceptance.md`](e2e-acceptance.md), [`docs/deployment/security-checklist.md`](security-checklist.md), and architectural screenshots under `docs/screenshots/m13/`.
