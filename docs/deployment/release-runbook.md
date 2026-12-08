# LITHPAR — Production Release Runbook

**Document Version:** 1.0.0  
**Status:** Authoritative Operational Procedure  

---

## 1. Release Lifecycle Stages

```mermaid
flowchart LR
    Stage1["1. Pre-Release Verification\n(Backend verify + Frontend test + Docker build)"] --> Stage2["2. Checkpoint & Tagging\n(Git Tag vX.Y.Z)"]
    Stage2 --> Stage3["3. Production Database Backup\n(scripts/backup-db.sh)"]
    Stage3 --> Stage4["4. Rolling Image Deployment\n(docker compose up -d)"]
    Stage4 --> Stage5["5. Post-Release Verification\n(Health probes + Smoke Tests)"]
```

---

## 2. Pre-Release Engineering Gate

Before triggering any production release, execute local verification checks:

1. **Backend Verification:**
   ```bash
   ./mvnw clean verify -DDB_PORT=5433
   ```
   *Requirement: 0 failures, 0 errors across complete test suite.*

2. **Frontend Verification:**
   ```bash
   cd frontend
   npm ci
   npx oxlint
   npm test
   npm run build
   cd ..
   ```
   *Requirement: 0 lint errors, 100% tests passing, clean Vite production bundle.*

3. **Docker Compose Validation:**
   ```bash
   docker compose -f docker-compose.prod.yml config --quiet
   ```

---

## 3. Deployment Execution Steps

1. **Create Pre-Release Database Snapshot:**
   ```bash
   ./scripts/backup-db.sh
   # Verify backup non-empty and note timestamp
   ```

2. **Pull Tagged Release on Target Production Host:**
   ```bash
   git fetch origin --tags
   git checkout tags/v1.0.0
   ```

3. **Build & Deploy Production Stack:**
   ```bash
   # Rebuild images without cache
   docker compose -f docker-compose.prod.yml build --no-cache

   # Launch containers
   docker compose -f docker-compose.prod.yml up -d
   ```

4. **Monitor Startup & Flyway Migrations:**
   ```bash
   docker compose -f docker-compose.prod.yml logs -f stockguard-app
   ```
   *Verify line: "Flyway Community Edition ... Successfully applied X migrations".*

---

## 4. Post-Release Smoke Verification

1. **Check Container Health Status:**
   ```bash
   docker compose -f docker-compose.prod.yml ps
   ```
   *All five Compose services—`postgres`, `stockguard-app`, `nginx` (container `stockguard-web`), `prometheus`, and `alertmanager` (container `stockguard-alertmanager`)—must report `healthy`. `health: starting` may appear temporarily during the configured startup period, but every service must reach `healthy` before release verification is considered successful.*

2. **Verify Public Nginx Health Probe:**
   ```bash
   curl -k -I https://localhost/healthz
   # Expect: HTTP/2 200
   ```

3. **Verify Actuator Public Blocking:**
   ```bash
   curl -k -I https://localhost/actuator/prometheus
   # Expect: HTTP/2 404
   ```

4. **Verify Frontend Application Ingress:**
   Navigate to `https://<your-domain>/` in a browser. Confirm login page renders, authenticates, and displays the LITHPAR operations console.

---

## 5. Immediate Rollback Procedure

If critical regressions or health check failures occur:

1. **Revert to Previous Git Tag:**
   ```bash
   git checkout tags/v_PREVIOUS_VERSION
   ```
2. **Re-deploy Previous Images:**
   ```bash
   docker compose -f docker-compose.prod.yml up -d --build
   ```
3. **If Database Rollback is Required:**
   Use only the verified pre-release snapshot. The existing [scripts/restore-db.sh](../../scripts/restore-db.sh) validates archive and target identifiers, verifies the sidecar checksum and archive readability, and applies protected-target checks. Interactive restoration to a protected active/persistent target requires the literal confirmation `OVERWRITE`; noninteractive use requires explicit `--force` after independent operator review. The script rejects restoration while any client sessions remain connected to the target database.

   Stop `stockguard-app` and disconnect every other client connected to the target database, including `psql` and database administration tools. The restore script aborts if any target-database session remains. Verify the archive without changing the database, and then run the restore interactively with `--clean` to replace existing objects while retaining the confirmation prompt:
   ```bash
   docker compose -f docker-compose.prod.yml stop stockguard-app
   ./scripts/restore-db.sh ./backups/stockguard_backup_PRE_RELEASE.dump stockguard --verify-only
   ./scripts/restore-db.sh ./backups/stockguard_backup_PRE_RELEASE.dump stockguard --clean
   # At the protected-target prompt, type OVERWRITE only after confirming the archive and target.
   docker compose -f docker-compose.prod.yml start stockguard-app
   ```
   Do not use `--force` to bypass archive, target, or operator review. The `pg_restore` phase uses `--single-transaction --exit-on-error`, making that phase transactional; the surrounding application rollback and post-restore role/grant normalization are not one atomic operation.
