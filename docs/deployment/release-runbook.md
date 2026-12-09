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

If critical regressions or health check failures occur, run all commands below in the same Bash session from the repository root. That session retains the rollback choice, any required verified archive path, the securely created restore-script path, and the nonsecret database identifiers read from the running containers. No password or secret is printed.

1. **Resolve Inputs and Preserve Known-Good Restore Tooling:**
   Enter the actual previous release tag and state whether database rollback is required. An application-only rollback does not require an archive or sidecar. For database rollback, enter the actual pre-release archive path when prompted; the archive and its `.sha256` sidecar must already exist. Resolve the database and role names from the running container so custom production names are passed to the restore script instead of relying on the operator's shell or `.env` being exported. Read `SPRING_DATASOURCE_URL` and `FLYWAY_URL` from the rendered production Compose configuration rather than the running application container, so the check still works when the failed application is stopped or crash-looping. Both URLs must use the `jdbc:postgresql://` scheme, target the internal `postgres` service on its standard port 5432, and name the running `POSTGRES_DB` database exactly. If either URL differs, the procedure stops before any checkout, restore-script extraction, database rename, or restore, because a stack pointing at another database server or database would keep serving the un-rolled-back data. Because `.env` or the Compose file of the rollback tag may target a different database than the failed release, the same validation runs again immediately after `git checkout`, against the rendered configuration of the previous stack itself, and stops before any database change if it differs.

   The selected application tag may predate the restore safeguards. Extract `restore-db.sh` from commit `3598c6d3c82ba90b577877b7098ce760da93cd5f` before checkout, or use a later independently reviewed version. This version supports `--verify-only` and `--clean` and enforces SHA-256 sidecar and active-session checks. `mktemp` creates a private, unpredictable path; retain `RESTORE_SCRIPT` for the entire rollback. Do not use an older restore script supplied by the reverted tag.
   ```bash
   assert_jdbc_targets_restore_db() {
     case "$2" in
       "jdbc:postgresql://postgres:5432/$POSTGRES_DB?"* | "jdbc:postgresql://postgres:5432/$POSTGRES_DB")
         :
         ;;
       *)
         printf '%s does not target the compose postgres service on port 5432 and the restore database: %s\n' "$1" "$2" >&2
         false
         ;;
     esac
   } &&
   read -r -p 'Previous release tag: ' PREVIOUS_TAG
   read -r -p 'Database rollback required? [y/N]: ' DATABASE_ROLLBACK
   PRE_RELEASE_BACKUP=''
   case "$DATABASE_ROLLBACK" in
     y|Y)
       DATABASE_ROLLBACK=y
       read -r -p 'Verified pre-release archive path: ' PRE_RELEASE_BACKUP
       ;;
     n|N|'')
       DATABASE_ROLLBACK=n
       ;;
     *)
       printf 'Enter y or n for database rollback.\n' >&2
       false
       ;;
   esac &&
   test -n "$PREVIOUS_TAG" &&
   if [ "$DATABASE_ROLLBACK" = "y" ]; then
     test -s "$PRE_RELEASE_BACKUP" &&
     test -f "${PRE_RELEASE_BACKUP}.sha256" &&
     POSTGRES_DB="$(docker compose -f docker-compose.prod.yml exec -T postgres printenv POSTGRES_DB)" &&
     POSTGRES_USER="$(docker compose -f docker-compose.prod.yml exec -T postgres printenv POSTGRES_USER)" &&
     OWNER_DB_USER="$(docker compose -f docker-compose.prod.yml exec -T postgres printenv OWNER_DB_USER)" &&
     APP_DB_USER="$(docker compose -f docker-compose.prod.yml exec -T postgres printenv APP_DB_USER)" &&
     export POSTGRES_DB POSTGRES_USER OWNER_DB_USER APP_DB_USER &&
     DATASOURCE_URL="$(docker compose -f docker-compose.prod.yml config | sed -n 's/^ *SPRING_DATASOURCE_URL: //p')" &&
     FLYWAY_DB_URL="$(docker compose -f docker-compose.prod.yml config | sed -n 's/^ *FLYWAY_URL: //p')" &&
     assert_jdbc_targets_restore_db 'Application datasource URL' "$DATASOURCE_URL" &&
     assert_jdbc_targets_restore_db 'Flyway URL' "$FLYWAY_DB_URL" &&
     printf 'Verified the datasource and Flyway URLs both target jdbc:postgresql://postgres:5432/%s\n' "$POSTGRES_DB" &&
     RESTORE_SCRIPT="$(mktemp "${TMPDIR:-/tmp}/lithpar-restore-db.XXXXXXXXXX")" &&
     git show 3598c6d3c82ba90b577877b7098ce760da93cd5f:scripts/restore-db.sh > "$RESTORE_SCRIPT" &&
     chmod 700 "$RESTORE_SCRIPT"
   fi &&
   git checkout "tags/${PREVIOUS_TAG}" &&
   if [ "$DATABASE_ROLLBACK" = "y" ]; then
     COMPOSE_CONFIG="$(docker compose -f docker-compose.prod.yml config)" &&
     assert_jdbc_targets_restore_db 'Checked-out datasource URL' "$(printf '%s\n' "$COMPOSE_CONFIG" | sed -n 's/^ *SPRING_DATASOURCE_URL: //p')" &&
     assert_jdbc_targets_restore_db 'Checked-out Flyway URL' "$(printf '%s\n' "$COMPOSE_CONFIG" | sed -n 's/^ *FLYWAY_URL: //p')" &&
     printf 'Verified the checked-out previous stack targets jdbc:postgresql://postgres:5432/%s\n' "$POSTGRES_DB"
   fi
   ```
   If any command fails, stop without continuing the chain. A failed input or required-archive check, identifier lookup, datasource/Flyway URL mismatch (wrong server, port, or database name), script extraction, or post-checkout revalidation does not rename or restore any database. A failed post-checkout revalidation leaves the previous tag checked out with no database or service change; reconcile the previous tag's Compose configuration or `.env` and run the procedure again. The application-only path (`DATABASE_ROLLBACK=n`) runs none of the PostgreSQL `docker compose exec` lookups, URL checks, or the restore-script extraction, so it succeeds even when the `postgres` container is stopped; it proceeds directly to `git checkout`.

2. **Build Previous Images Without Starting the Application:**
   ```bash
   docker compose -f docker-compose.prod.yml stop stockguard-app &&
   docker compose -f docker-compose.prod.yml build
   ```
   If `DATABASE_ROLLBACK=n`, deploy the previous stack with `docker compose -f docker-compose.prod.yml up -d` and skip the remaining steps. If `DATABASE_ROLLBACK=y`, keep `stockguard-app` stopped and continue; do not start the application or public ingress before restoration succeeds.

3. **Restore into a Fresh Database While Preserving the Original:**
   Disconnect every client connected to the database named by `POSTGRES_DB`, including `psql` and database administration tools. Run the following as one Bash command chain. It stops the application and public ingress, verifies the archive before changing the database, renames the current database to preserve it, restores into a newly created empty database with the original name, and starts only PostgreSQL and the application for private verification if every preceding command succeeds.
   ```bash
   ROLLBACK_DB="stockguard_pre_rollback_$(date -u +%Y%m%d_%H%M%S)" &&
   printf 'Preserving current database as %s\n' "$ROLLBACK_DB" &&
   docker compose -f docker-compose.prod.yml stop stockguard-app nginx &&
   "$RESTORE_SCRIPT" "$PRE_RELEASE_BACKUP" "$POSTGRES_DB" --verify-only &&
   printf '%s\n' 'ALTER DATABASE :"target_db" RENAME TO :"rollback_db";' |
   docker compose -f docker-compose.prod.yml exec -T postgres psql -U "$POSTGRES_USER" -d postgres -v ON_ERROR_STOP=1 -v target_db="$POSTGRES_DB" -v rollback_db="$ROLLBACK_DB" &&
   "$RESTORE_SCRIPT" "$PRE_RELEASE_BACKUP" "$POSTGRES_DB" &&
   docker compose -f docker-compose.prod.yml up -d postgres stockguard-app
   ```
   The `psql` variables quote the validated database identifiers without interpolating them into SQL text. At the protected-target prompt, type `OVERWRITE` only after confirming the archive and target. If any command fails or confirmation is rejected, the chain does not start the application or public ingress; confirm `stockguard-app` and `nginx` are stopped and use Step 4. Because Step 1 validated the checked-out stack's effective `SPRING_DATASOURCE_URL` and `FLYWAY_URL`, read from its rendered Compose configuration, against the `postgres` service on port 5432 and `POSTGRES_DB`, and the restored database reuses that exact name, the existing application and Flyway URLs activate it without changing credentials or connection configuration.

   Keep `nginx` stopped so no public writes can be accepted during verification. Run `docker compose -f docker-compose.prod.yml ps`; PostgreSQL and `stockguard-app` must report `healthy`. Verify the restored data and application readiness through internal or loopback access only. Only after verification succeeds, run `docker compose -f docker-compose.prod.yml up -d` to start the remaining services and public ingress, then confirm every service reports `healthy`. If verification fails, keep `stockguard-app` and `nginx` stopped and use Step 4.

   Record the printed `ROLLBACK_DB` name and retain that previous database. `--clean` is intentionally not used: it does not remove post-snapshot objects and can fail on their dependencies. The `pg_restore` phase is transactional, but the surrounding rename, role/grant normalization, and application deployment are not one atomic operation.

4. **Fail Back if Restoration or Post-Restore Verification Fails:**
   Keep `stockguard-app` and `nginx` stopped and disconnect other database clients. Check both database names before any rename. If archive verification failed before the original rename, `ROLLBACK_DB` does not exist and the current `POSTGRES_DB` is the untouched original; leave it in place. Only when the saved original exists may this chain preserve a failed replacement as `FAILED_DB` and rename the saved original back to `POSTGRES_DB`. If neither required state matches, stop without starting public ingress. Do not drop either preserved database during failback.
   ```bash
   docker compose -f docker-compose.prod.yml stop stockguard-app nginx &&
   ROLLBACK_EXISTS="$(
   printf '%s\n' "SELECT count(*) FROM pg_database WHERE datname = :'rollback_db';" |
   docker compose -f docker-compose.prod.yml exec -T postgres psql -U "$POSTGRES_USER" -d postgres -v ON_ERROR_STOP=1 -v rollback_db="$ROLLBACK_DB" -tA
   )" &&
   TARGET_EXISTS="$(
   printf '%s\n' "SELECT count(*) FROM pg_database WHERE datname = :'target_db';" |
   docker compose -f docker-compose.prod.yml exec -T postgres psql -U "$POSTGRES_USER" -d postgres -v ON_ERROR_STOP=1 -v target_db="$POSTGRES_DB" -tA
   )" &&
   FAILED_DB="stockguard_failed_$(date -u +%Y%m%d_%H%M%S)" &&
   case "${ROLLBACK_EXISTS}:${TARGET_EXISTS}" in
     0:1)
       printf 'No renamed original exists; preserving untouched current database %s\n' "$POSTGRES_DB"
       ;;
     1:0)
       printf '%s\n' 'ALTER DATABASE :"rollback_db" RENAME TO :"target_db";' |
       docker compose -f docker-compose.prod.yml exec -T postgres psql -U "$POSTGRES_USER" -d postgres -v ON_ERROR_STOP=1 -v rollback_db="$ROLLBACK_DB" -v target_db="$POSTGRES_DB"
       ;;
     1:1)
       printf '%s\n' 'ALTER DATABASE :"target_db" RENAME TO :"failed_db";' |
       docker compose -f docker-compose.prod.yml exec -T postgres psql -U "$POSTGRES_USER" -d postgres -v ON_ERROR_STOP=1 -v target_db="$POSTGRES_DB" -v failed_db="$FAILED_DB" &&
       printf '%s\n' 'ALTER DATABASE :"rollback_db" RENAME TO :"target_db";' |
       docker compose -f docker-compose.prod.yml exec -T postgres psql -U "$POSTGRES_USER" -d postgres -v ON_ERROR_STOP=1 -v rollback_db="$ROLLBACK_DB" -v target_db="$POSTGRES_DB"
       ;;
     *)
       printf 'Cannot fail back safely: saved-original count=%s, current-target count=%s\n' "$ROLLBACK_EXISTS" "$TARGET_EXISTS" >&2
       false
       ;;
   esac &&
   docker compose -f docker-compose.prod.yml up -d postgres stockguard-app
   ```
   Keep `nginx` stopped until PostgreSQL and `stockguard-app` report `healthy` and the original database has been verified through internal or loopback access. Then run `docker compose -f docker-compose.prod.yml up -d` and confirm every service reports `healthy`. If the failback chain fails, do not start public ingress; preserve the recorded database names and current state for diagnosis.

   After either the rollback or failback is accepted, remove only the temporary script with `rm -f -- "$RESTORE_SCRIPT"`. Retain `ROLLBACK_DB` and any `FAILED_DB` until a separate reviewed retention decision; no command in this procedure deletes them.
