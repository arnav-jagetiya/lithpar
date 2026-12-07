# STOCKGUARD — Database Backup, Restoration & Disaster Recovery Procedure

**Document Version:** 1.1.0  
**Status:** Authoritative  
**Target RPO (Recovery Point Objective):** <= 1 Hour (assuming hourly cron + offsite shipping)  
**Target RTO (Recovery Time Objective):** <= 15 Minutes  

---

## 1. Backup Strategy Overview

STOCKGUARD uses PostgreSQL's native custom archive format (`pg_dump -Fc`) via [scripts/backup-db.sh](../../scripts/backup-db.sh) and [scripts/backup-db.ps1](../../scripts/backup-db.ps1), paired with cryptographic integrity and metadata verification:

- **Compressed Custom Archive (`-Fc`):** Enables compressed snapshots (`stockguard_backup_YYYYMMDD_HHMMSS.dump`) and selective/transactional restoration via `pg_restore`.
- **Atomic Staging & Stream Verification:** Dumps are staged to `.tmp`, verified inside the PostgreSQL runtime with both `pg_restore -l` (TOC check) and `pg_restore -f /dev/null` (full compressed stream decompression), and only promoted after passing checks. Incomplete files are deleted automatically on errors or signals.
- **Sidecar Verification & Metadata:** Each successful backup writes companion `.sha256` and `.meta.json` files (UTC timestamp, database, source container, PostgreSQL server version, latest Flyway migration version/count, byte size, SHA-256 digest, and duration — zero credentials logged or saved).
- **ADR-002 Role Preservation:** Restores assign schema and object ownership to `OWNER_DB_USER` (`stockguard_owner`, non-extension objects only) and enforce least-privilege runtime DML grants (`USAGE` + `SELECT, INSERT, UPDATE, DELETE` + sequence/function execution, zero `CREATE` DDL) for `APP_DB_USER` (`stockguard_app`).

---

## 2. Automated Backup Execution

### Linux / Production Cron

```bash
# Execute manual backup
./scripts/backup-db.sh

# Accepted environment variables:
# - PG_CONTAINER_NAME      (default: stockguard-postgres)
# - POSTGRES_DB            (default: stockguard)
# - POSTGRES_USER          (default: postgres)
# - BACKUP_DIR             (default: ./backups)
# - BACKUP_RETENTION_DAYS  (default: 7; prunes expired .dump + .sha256 + .meta.json)
# - BACKUP_PREFIX          (default: stockguard_backup)
# - BACKUP_VERIFY          (default: true)
```

Example hourly cron entry (`/etc/cron.d/stockguard-db-backup`):

```cron
# Run verified database backup every hour at minute 0; retain 7 days locally
0 * * * * root /opt/stockguard/scripts/backup-db.sh >> /var/log/stockguard-backup.log 2>&1
```

### Windows / PowerShell

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\backup-db.ps1
```

Optional switches: `-ContainerName`, `-Database`, `-User`, `-BackupDir`, `-RetentionDays`, `-BackupPrefix`, `-SkipVerify`.

---

## 3. Database Restoration Procedure

Restorations are performed using [scripts/restore-db.sh](../../scripts/restore-db.sh) or [scripts/restore-db.ps1](../../scripts/restore-db.ps1).

### Restoration Syntax

```bash
# Linux / Bash
./scripts/restore-db.sh <path-to-dump-file> <target-database-name> [--force] [--clean] [--dr-test] [--verify-only] [--allow-legacy-no-checksum] [--container <name>]

# Windows / PowerShell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\restore-db.ps1 `
  -BackupFile <path-to-dump-file> `
  -TargetDatabase <target-database-name> `
  [-Force] [-Clean] [-DrTest] [-VerifyOnly] [-AllowLegacyNoChecksum] [-ContainerName <name>]
```

> [!CAUTION]
> **Safeguards & Pre-Flight Checks:**
> - Target database name is **mandatory** and validated strictly against `^[a-zA-Z_][a-zA-Z0-9_]*$`.
> - `-DrTest` / `--dr-test` (or `DR_TEST_ONLY=1` / `E2E_MODE=1`) enforces a strict container allowlist (`^stockguard-(e2e|dr|restore|test)-...`) **and** inspects `docker inspect` mounts, networks, and Compose project labels so even an alias-named container pointing to persistent `stockguard-postgres-data` / `stockguard-staging-postgres-data` volumes, networks, or projects is rejected even when `-Force` is passed.
> - Restoring into active/protected targets (`stockguard`, `$POSTGRES_DB`, or container `POSTGRES_DB` inspected from Docker) fails fast in non-interactive shells without `-Force` / `--force` and requires typing `OVERWRITE` interactively.
> - Overwriting an existing populated database requires `-Clean` / `--clean` (or `-Force` / `--force`) and refuses while active sessions (`pg_stat_activity`) remain connected.
> - **Explicit Checksum Policy:** `.sha256` sidecar verification is **mandatory by default**. Missing `.sha256` fails closed (and `.meta.json` without `.sha256` is always rejected as an incomplete backup set); pre-M8-E legacy archives lacking sidecars require explicit `-AllowLegacyNoChecksum` / `--allow-legacy-no-checksum`. Every restore also validates `pg_restore -l`, full `pg_restore -f /dev/null` payload decompression, superuser privilege, and `stockguard_owner` / `stockguard_app` roles before mutating target state.
> - Restoration executes inside `--single-transaction --exit-on-error --no-owner`, rolling back cleanly on mid-restore errors and automatically dropping a newly created target DB if restoration fails.

### A. Isolated Non-Destructive Backup Verification (`--verify-only` / Temp DB)

To verify archive integrity without altering any database:

```bash
./scripts/restore-db.sh ./backups/stockguard_backup_YYYYMMDD_HHMMSS.dump stockguard_verify_tmp --verify-only
```

Or run a full automated source -> backup -> fresh target -> app smoke verification drill using disposable containers:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-dr.ps1
```

### B. Full Production Database Recovery

When recovering a corrupted or replacement production PostgreSQL cluster initialized with `backend/init-db/01-init-roles.sh`:

```bash
# 1. Stop backend application so zero active database sessions remain
docker compose -f docker-compose.prod.yml stop stockguard-app

# 2. Restore backup atomically into stockguard (--clean --if-exists handled automatically with --force)
./scripts/restore-db.sh ./backups/stockguard_backup_LATEST.dump stockguard --force

# 3. Verify mathematical balance-to-ledger consistency (0 unexplained discrepancies)
docker exec stockguard-postgres psql -U postgres -d stockguard -c "
SELECT
    COUNT(*) AS total_balances,
    COUNT(CASE WHEN b.on_hand <> COALESCE(l.ledger_on_hand, 0) THEN 1 END) AS on_hand_mismatches,
    COUNT(CASE WHEN b.reserved <> COALESCE(l.ledger_reserved, 0) THEN 1 END) AS reserved_mismatches
FROM inventory_balances b
LEFT JOIN (
    SELECT organization_id, warehouse_id, product_id,
           SUM(on_hand_delta) AS ledger_on_hand,
           SUM(reserved_delta) AS ledger_reserved
    FROM inventory_ledger_entries
    GROUP BY organization_id, warehouse_id, product_id
) l ON b.organization_id = l.organization_id AND b.warehouse_id = l.warehouse_id AND b.product_id = l.product_id;
"

# 4. Restart backend application (Flyway validates V1..V5.1 cleanly as stockguard_owner)
docker compose -f docker-compose.prod.yml start stockguard-app
```

---

## 4. Verification Evidence & Measured Recovery Metrics (M8-E)

Executed locally on **2026-12-07** via both [scripts/verify-dr.ps1](../../scripts/verify-dr.ps1) (PowerShell on Windows) and cross-platform WSL2 Ubuntu Linux (`GNU bash 5.3.9`) executing [scripts/backup-db.sh](../../scripts/backup-db.sh) / [scripts/restore-db.sh](../../scripts/restore-db.sh) across isolated PostgreSQL 16 + Spring Boot 4 (`SPRING_PROFILES_ACTIVE=prod`) + Nginx TLS containers (`stockguard-dr-src-*` -> fresh `stockguard-dr-tgt-*`), leaving production and staging untouched:

| Phase / Metric | Measured Result (`verify-dr.ps1`) | Timing Definition / Notes |
| --- | --- | --- |
| **Backup Duration (`backup-db.ps1`)** | `2.826 s` (`2825 ms`) | Pre-recovery phase: `pg_dump -Fc`, `pg_restore -l` + stream decompression verify, `.sha256`, `.meta.json` |
| **Backup Archive Size** | `118,782 bytes` (`~116.0 KB`) | Multi-org seeded dataset (`108,409 bytes` / `3s` in Linux Bash drill) |
| **Target PG Provisioning** | `4.942 s` (`4941 ms`) | Fresh isolated target PostgreSQL 16 container + `01-init-roles.sh` |
| **Primary Restore (`restore-db.ps1`)** | `4.674 s` (`4673 ms`) | Fresh empty target `stockguard` DB: checksum + stream verify + `--single-transaction` + ADR-002 roles |
| **DB Integrity & Trigger Verification** | `6.674 s` (`6674 ms`) | Exact source-vs-restored SQL parity across 19 domain tables + `flyway_schema_history` + `NUMERIC(19,4)` sums + V2/V5.1 trigger checks |
| **App Boot & Flyway Validation** | `21.850 s` (`21849 ms`) | Cold Spring Boot 4 + Flyway `v5.1` validation + Hikari `stockguard_app` + Nginx HTTPS readiness |
| **App Smoke & Live Write Test** | `2.565 s` (`2564 ms`) | Login + `/api/auth/refresh` + balances/orders/transfers/discrepancies + live `+2.6250 KG` receipt mutation |
| **Recovery Time (`Restore + Verify + App`)** | `33.196 s` (`33196 ms`) | Exact sum `4673 + 6674 + 21849 ms` (zero omitted or double-counted recovery steps) |
| **End-to-End w/ Provisioning & Smoke** | `40.701 s` (`40701 ms`) | Exact sum `4941 + 33196 + 2564 ms` on local Docker host (excludes offsite download/VM provisioning) |

### What This Verification Establishes vs. Production Limits

- **Established by actual execution:** Both PowerShell (`verify-dr.ps1`) and Linux Bash (`backup-db.sh` / `restore-db.sh` under `GNU bash 5.3.9`) cleanly back up, verify, restore into fresh targets, preserve Flyway `V1`–`V5.1` history, 13 user triggers, `NUMERIC(19,4)` precision, dual-role ownership (`stockguard_owner`), DML-only runtime access (`stockguard_app`), JWT refresh cookies, and live transactional writes. All failure paths — including missing/corrupt archives (even with matching `.sha256`), tampered/missing `.sha256`, invalid SQL names, missing containers, alias containers carrying persistent Compose labels under `-DrTest -Force`, caller `POSTGRES_DB` spoofing, missing/insufficient roles, populated-DB guard without `-Clean`/`-Force`, and true mid-restore `--single-transaction` rollback & auto-created DB drop — exited nonzero with zero side effects.
- **Not established by this local drill:** Large-volume multi-GB `pg_dump`/`pg_restore` throughput, external object-storage upload/download network latency (`S3`/`GCS`), GPG encryption/decryption overhead, and real cloud VM cold provisioning time (which govern real-world **RTO <= 15m** at scale), as well as unattended cron reliability and point-in-time WAL shipping between hourly snapshots (**RPO <= 1h**).

---

## 5. Offsite Backup & Encryption Recommendations

- **Offsite Shipping:** Synchronize `./backups/` (`.dump`, `.sha256`, `.meta.json`) to an immutable object store (e.g., AWS S3, Cloudflare R2, Google Cloud Storage with Object Lock).
- **At-Rest Encryption:** Encrypt backup archives before offsite transfer using GPG or `age`:
  ```bash
  gpg --symmetric --cipher-algo AES256 ./backups/stockguard_backup_*.dump
  ```
