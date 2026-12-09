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

If critical regressions or health check failures occur, run all commands below in the same Bash session from the repository root. That session retains the verified archive path, the securely created restore-script path, and the nonsecret database identifiers read from the running PostgreSQL container. No password or secret is printed.

1. **Resolve Inputs and Preserve Known-Good Restore Tooling:**
   Enter the actual previous release tag and pre-release archive path when prompted; do not substitute placeholders. The archive and its `.sha256` sidecar must already exist. Resolve the database and role names from the running container so custom production names are passed to the restore script instead of relying on the operator's shell or `.env` being exported.

   The selected application tag may predate the restore safeguards. Extract `restore-db.sh` from commit `3598c6d3c82ba90b577877b7098ce760da93cd5f` before checkout, or use a later independently reviewed version. This version supports `--verify-only` and `--clean` and enforces SHA-256 sidecar and active-session checks. `mktemp` creates a private, unpredictable path; retain `RESTORE_SCRIPT` for the entire rollback. Do not use an older restore script supplied by the reverted tag.
   ```bash
   read -r -p 'Previous release tag: ' PREVIOUS_TAG
   read -r -p 'Verified pre-release archive path: ' PRE_RELEASE_BACKUP
   test -n "$PREVIOUS_TAG" &&
   test -s "$PRE_RELEASE_BACKUP" &&
   test -f "${PRE_RELEASE_BACKUP}.sha256" &&
   POSTGRES_DB="$(docker compose -f docker-compose.prod.yml exec -T postgres printenv POSTGRES_DB)" &&
   POSTGRES_USER="$(docker compose -f docker-compose.prod.yml exec -T postgres printenv POSTGRES_USER)" &&
   OWNER_DB_USER="$(docker compose -f docker-compose.prod.yml exec -T postgres printenv OWNER_DB_USER)" &&
   APP_DB_USER="$(docker compose -f docker-compose.prod.yml exec -T postgres printenv APP_DB_USER)" &&
   export POSTGRES_DB POSTGRES_USER OWNER_DB_USER APP_DB_USER &&
   RESTORE_SCRIPT="$(mktemp "${TMPDIR:-/tmp}/lithpar-restore-db.XXXXXXXXXX")" &&
   git show 3598c6d3c82ba90b577877b7098ce760da93cd5f:scripts/restore-db.sh > "$RESTORE_SCRIPT" &&
   chmod 700 "$RESTORE_SCRIPT" &&
   git checkout "tags/${PREVIOUS_TAG}"
   ```
   If any command fails, stop without continuing the chain. A failed archive/input check, identifier lookup, or script extraction does not change the database.

2. **Build Previous Images Without Starting the Application:**
   ```bash
   docker compose -f docker-compose.prod.yml stop stockguard-app &&
   docker compose -f docker-compose.prod.yml build
   ```
   If no database rollback is required, deploy the previous stack with `docker compose -f docker-compose.prod.yml up -d` and skip the remaining steps. If database rollback is required, keep `stockguard-app` stopped and continue; do not run `up -d` before restoration succeeds.

3. **Restore into a Fresh Database While Preserving the Original:**
   Disconnect every client connected to the database named by `POSTGRES_DB`, including `psql` and database administration tools. Run the following as one Bash command chain. It confirms the application stop, verifies the archive before changing the database, renames the current database to preserve it, restores into a newly created empty database with the original name, and deploys the previous stack only if every preceding command succeeds.
   ```bash
   ROLLBACK_DB="stockguard_pre_rollback_$(date -u +%Y%m%d_%H%M%S)" &&
   printf 'Preserving current database as %s\n' "$ROLLBACK_DB" &&
   docker compose -f docker-compose.prod.yml stop stockguard-app &&
   "$RESTORE_SCRIPT" "$PRE_RELEASE_BACKUP" "$POSTGRES_DB" --verify-only &&
   printf '%s\n' 'ALTER DATABASE :"target_db" RENAME TO :"rollback_db";' |
   docker compose -f docker-compose.prod.yml exec -T postgres psql -U "$POSTGRES_USER" -d postgres -v ON_ERROR_STOP=1 -v target_db="$POSTGRES_DB" -v rollback_db="$ROLLBACK_DB" &&
   "$RESTORE_SCRIPT" "$PRE_RELEASE_BACKUP" "$POSTGRES_DB" &&
   docker compose -f docker-compose.prod.yml up -d
   ```
   The `psql` variables quote the validated database identifiers without interpolating them into SQL text. At the protected-target prompt, type `OVERWRITE` only after confirming the archive and target. If any command fails or confirmation is rejected, the chain does not deploy the application; confirm `stockguard-app` is stopped and use Step 4. Because the restored database reuses the original `POSTGRES_DB` name, the existing application and Flyway URLs activate it without changing credentials or connection configuration.

   Record the printed `ROLLBACK_DB` name and retain that previous database. Run `docker compose -f docker-compose.prod.yml ps`; every service must reach `healthy` before rollback verification succeeds. `--clean` is intentionally not used: it does not remove post-snapshot objects and can fail on their dependencies. The `pg_restore` phase is transactional, but the surrounding rename, role/grant normalization, and application deployment are not one atomic operation.

4. **Fail Back if Restoration or Post-Restore Verification Fails:**
   Keep the application stopped and disconnect other database clients. This chain preserves a failed replacement database when one exists, renames the saved original back to `POSTGRES_DB`, and only then deploys the previous stack. If the restore script already removed its newly created failed target, the existence check safely skips that rename. Do not drop either preserved database during failback.
   ```bash
   docker compose -f docker-compose.prod.yml stop stockguard-app &&
   FAILED_DB="stockguard_failed_$(date -u +%Y%m%d_%H%M%S)" &&
   TARGET_EXISTS="$(
   printf '%s\n' "SELECT 1 FROM pg_database WHERE datname = :'target_db';" |
   docker compose -f docker-compose.prod.yml exec -T postgres psql -U "$POSTGRES_USER" -d postgres -v ON_ERROR_STOP=1 -v target_db="$POSTGRES_DB" -tA
   )" &&
   if [ "$TARGET_EXISTS" = "1" ]; then
     printf '%s\n' 'ALTER DATABASE :"target_db" RENAME TO :"failed_db";' |
     docker compose -f docker-compose.prod.yml exec -T postgres psql -U "$POSTGRES_USER" -d postgres -v ON_ERROR_STOP=1 -v target_db="$POSTGRES_DB" -v failed_db="$FAILED_DB"
   fi &&
   printf '%s\n' 'ALTER DATABASE :"rollback_db" RENAME TO :"target_db";' |
   docker compose -f docker-compose.prod.yml exec -T postgres psql -U "$POSTGRES_USER" -d postgres -v ON_ERROR_STOP=1 -v rollback_db="$ROLLBACK_DB" -v target_db="$POSTGRES_DB" &&
   docker compose -f docker-compose.prod.yml up -d
   ```
   Confirm all services become healthy. After either the rollback or failback is accepted, remove only the temporary script with `rm -f -- "$RESTORE_SCRIPT"`. Retain `ROLLBACK_DB` and any `FAILED_DB` until a separate reviewed retention decision; no command in this procedure deletes them.
