# STOCKGUARD — Disaster Recovery & Business Continuity Plan

**Document Version:** 1.1.0  
**Status:** Authoritative  
**Target RPO:** <= 1 Hour *(with hourly cron + offsite backup sync)* | **Target RTO:** <= 15 Minutes  

---

## 1. Disaster Classification & Response Protocols

```mermaid
flowchart TD
    Incident["Incident Detected"] --> Assess{"Incident Severity Assessment"}
    Assess -->|"Database Corruption / Bad DDL"| ScenarioA["Scenario A: Atomic Point-in-Time Restore\n(scripts/restore-db.sh --force)"]
    Assess -->|"Host Server / Hardware Failure"| ScenarioB["Scenario B: Standby Host Infrastructure Re-provisioning\n(01-init-roles + Restore + Compose Up)"]
    Assess -->|"Application Hang / Memory Leak"| ScenarioC["Scenario C: Rolling Container Restart\n(docker compose restart)"]
    Assess -->|"Compromised Secrets"| ScenarioD["Scenario D: Emergency Secret Rotation\n(Token invalidation + ALTER ROLE passwords)"]

    ScenarioA --> PostVerify["Post-Recovery Mathematical Reconciliation & Smoke Check"]
    ScenarioB --> PostVerify
    ScenarioC --> PostVerify
    ScenarioD --> PostVerify
    PostVerify --> DeclareResolved["Declare Service Restored"]
```

---

## 2. Recovery Procedures by Scenario

### Scenario A: Logical Database Corruption / Human Error
- **Symptom:** Unintended data modification, invalid batch transaction, or database inconsistency.
- **Target RTO:** <= 10 minutes *(verified locally at ~33.20s core recovery / ~40.70s with DB provisioning + live API smoke via [scripts/verify-dr.ps1](../../scripts/verify-dr.ps1))*.
- **Prerequisites:** Validated `.dump` archive + `.sha256` sidecar; target cluster initialized with `stockguard_owner` and `stockguard_app`.
- **Action:**
  1. Immediately stop the backend application so zero active database sessions remain:
     ```bash
     docker compose -f docker-compose.prod.yml stop stockguard-app
     ```
  2. Locate and verify the latest archive before mutating production:
     ```bash
     ./scripts/restore-db.sh ./backups/stockguard_backup_VALID_TIMESTAMP.dump stockguard --verify-only
     ```
  3. Restore atomically inside `--single-transaction` (`--force` applies `--clean --if-exists` and restores `stockguard_owner` ownership / `stockguard_app` DML grants):
     ```bash
     ./scripts/restore-db.sh ./backups/stockguard_backup_VALID_TIMESTAMP.dump stockguard --force
     ```
  4. Start application: `docker compose -f docker-compose.prod.yml start stockguard-app`.
  5. Verify `/actuator/health/readiness` and run balance-to-ledger reconciliation parity check (see [database-backup-and-restore.md](database-backup-and-restore.md#b-full-production-database-recovery)).

### Scenario B: Total Host Infrastructure Failure
- **Symptom:** Physical server loss, VM termination, or availability-zone outage.
- **Target RTO:** <= 15 minutes *(depends on VM provisioning speed and offsite download bandwidth; not measured in single-host local drills)*.
- **Action:**
  1. Provision host with Docker Engine + Docker Compose v2 and clone STOCKGUARD.
  2. Restore `.env` from secrets manager and download the latest verified backup archive + `.sha256` from offsite object storage.
  3. Start PostgreSQL first so `backend/init-db/01-init-roles.sh` provisions `stockguard_owner` and `stockguard_app`:
     ```bash
     docker compose -f docker-compose.prod.yml up -d postgres
     ```
  4. Restore data into the fresh database:
     ```bash
     ./scripts/restore-db.sh ./backups/latest.dump stockguard --force
     ```
  5. Launch the remaining stack services and confirm Flyway (`v5.1` clean) and Nginx `/healthz`:
     ```bash
     docker compose -f docker-compose.prod.yml up -d
     ```
  6. Update DNS records to point to the replacement host.

### Scenario C: Secret Compromise
- **Symptom:** Exposed `.env` file, compromised database credentials, or leaked JWT signing secret.
- **Target RTO:** 5 minutes.
- **Action:**
  1. Generate new credentials (`openssl rand -base64 64` for JWT, `openssl rand -base64 32` for DB roles).
  2. Rotate database role passwords in PostgreSQL as superuser (`postgres`):
     ```bash
     docker exec stockguard-postgres psql -U postgres -d postgres -c "
     ALTER USER stockguard_app WITH PASSWORD 'NEW_APP_PASSWORD';
     ALTER USER stockguard_owner WITH PASSWORD 'NEW_OWNER_PASSWORD';
     "
     ```
  3. Update `.env` with new secrets.
  4. Restart `stockguard-app`: `docker compose -f docker-compose.prod.yml restart stockguard-app`.

---

## 3. Scheduled Disaster Recovery Drills

To continuously validate backup archives, dual-role permissions, and application startup compatibility:
- **Procedure:** Execute `.\scripts\verify-dr.ps1` (disposable dual-stack verification) on Windows/CI, or `./scripts/restore-db.sh <archive> stockguard_restore_test --dr-test` against a non-production PostgreSQL instance.
- **Failure Handling & Known Boundaries:**
  - `restore-db.*` aborts before touching any database if `.sha256` is missing (for non-legacy archives) or mismatches, `.meta.json` lacks `.sha256`, `pg_restore -f /dev/null` detects stream truncation/corruption, `stockguard_owner`/`stockguard_app` roles are missing, active client sessions exist, or `-DrTest`/`--dr-test` targets a non-allowlisted or persistent prod/staging container (`docker inspect` volume/network/Compose-label checks).
  - Measured local DR recovery time (`33.20 s` core recovery / `40.70 s` end-to-end on a `118.8 KB` archive; `2.83 s` backup) validates script mechanics, cross-platform Windows PowerShell & Linux Bash execution, and schema/app compatibility, not multi-gigabyte production throughput or external S3 transfer latency. See [database-backup-and-restore.md](database-backup-and-restore.md#4-verification-evidence--measured-recovery-metrics-m8-e) for full metrics.
