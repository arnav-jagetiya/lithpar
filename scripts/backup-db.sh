#!/usr/bin/env bash
# ==============================================================================
# STOCKGUARD — Automated PostgreSQL Database Backup Script (ADR-002 / M8-E Hardened)
# ==============================================================================
# Performs a consistent custom-format backup (pg_dump -Fc), validates archive
# TOC + full compressed stream payload before promotion, emits SHA-256 digest &
# JSON metadata sidecars, removes partial files on error, and enforces retention.
# Never logs passwords or secrets.
# ==============================================================================

set -euo pipefail

CONTAINER_NAME="${PG_CONTAINER_NAME:-stockguard-postgres}"
DB_NAME="${POSTGRES_DB:-stockguard}"
DB_USER="${POSTGRES_USER:-postgres}"
BACKUP_DIR="${BACKUP_DIR:-./backups}"
RETENTION_DAYS="${BACKUP_RETENTION_DAYS:-7}"
BACKUP_PREFIX="${BACKUP_PREFIX:-stockguard_backup}"
BACKUP_VERIFY="${BACKUP_VERIFY:-true}"

validate_identifier() {
    local identifier="$1"
    local label="$2"
    if [[ ! "${identifier}" =~ ^[a-zA-Z_][a-zA-Z0-9_]*$ ]]; then
        echo "ERROR: Invalid ${label} '${identifier}'. Only letters, digits, and underscores starting with a letter/underscore are permitted." >&2
        exit 1
    fi
}

validate_identifier "${DB_NAME}" "POSTGRES_DB"
validate_identifier "${DB_USER}" "POSTGRES_USER"
if [[ ! "${BACKUP_PREFIX}" =~ ^[a-zA-Z0-9_-]+$ ]]; then
    echo "ERROR: Invalid BACKUP_PREFIX '${BACKUP_PREFIX}'." >&2
    exit 1
fi
if ! [[ "${RETENTION_DAYS}" =~ ^[0-9]+$ ]]; then
    echo "ERROR: Invalid BACKUP_RETENTION_DAYS '${RETENTION_DAYS}'. Must be a non-negative integer." >&2
    exit 1
fi

mkdir -p "${BACKUP_DIR}"
BACKUP_DIR_ABS=$(cd "${BACKUP_DIR}" && pwd)

TIMESTAMP=$(date -u +"%Y%m%d_%H%M%S")
BASE_NAME="${BACKUP_PREFIX}_${TIMESTAMP}"
TARGET_PATH="${BACKUP_DIR_ABS}/${BASE_NAME}.dump"
SUFFIX=1
while [ -e "${TARGET_PATH}" ] || [ -e "${TARGET_PATH}.tmp" ]; do
    BASE_NAME="${BACKUP_PREFIX}_${TIMESTAMP}_${SUFFIX}"
    TARGET_PATH="${BACKUP_DIR_ABS}/${BASE_NAME}.dump"
    SUFFIX=$((SUFFIX + 1))
done

STAGING_PATH="${TARGET_PATH}.tmp"
SHA_PATH="${TARGET_PATH}.sha256"
META_PATH="${TARGET_PATH}.meta.json"
CONTAINER_TEMP="/tmp/${BASE_NAME}.dump.tmp"
USE_DOCKER="false"

cleanup() {
    local exit_code=$?
    if [ "${USE_DOCKER}" = "true" ]; then
        docker exec "${CONTAINER_NAME}" rm -f "${CONTAINER_TEMP}" >/dev/null 2>&1 || true
    fi
    if [ "${exit_code}" -ne 0 ]; then
        rm -f "${STAGING_PATH}" "${TARGET_PATH}" "${SHA_PATH}" "${META_PATH}" || true
    fi
    exit "${exit_code}"
}
trap cleanup EXIT INT TERM

START_NS=$(date +%s)
echo "[$(date -u +"%Y-%m-%dT%H:%M:%SZ")] Starting StockGuard database backup..."
echo "  Target Database : ${DB_NAME}"
echo "  Container       : ${CONTAINER_NAME}"
echo "  Output File     : ${TARGET_PATH}"

if docker ps --format '{{.Names}}' | tr -d '\r' | grep -Eq "^${CONTAINER_NAME}\$"; then
    USE_DOCKER="true"
    echo "  Executing backup via running Docker container: ${CONTAINER_NAME}..."
    docker exec "${CONTAINER_NAME}" pg_isready -U "${DB_USER}" -d "${DB_NAME}" >/dev/null
    DB_EXISTS=$(docker exec "${CONTAINER_NAME}" psql -U "${DB_USER}" -d postgres -tAc "SELECT 1 FROM pg_database WHERE datname = '${DB_NAME}'" | tr -d '\r')
    if [ "${DB_EXISTS}" != "1" ]; then
        echo "ERROR: Source database '${DB_NAME}' does not exist in container '${CONTAINER_NAME}'." >&2
        exit 1
    fi

    docker exec "${CONTAINER_NAME}" pg_dump -U "${DB_USER}" -d "${DB_NAME}" -Fc --no-password -f "${CONTAINER_TEMP}"
    if [ "${BACKUP_VERIFY}" = "true" ]; then
        echo "  Verifying archive integrity inside container (TOC + stream payload decompression)..."
        docker exec "${CONTAINER_NAME}" sh -c "pg_restore -l \"${CONTAINER_TEMP}\" >/dev/null && pg_restore -f /dev/null \"${CONTAINER_TEMP}\""
    fi
    docker exec "${CONTAINER_NAME}" cat "${CONTAINER_TEMP}" > "${STAGING_PATH}"
    PG_VERSION=$(docker exec "${CONTAINER_NAME}" psql -U "${DB_USER}" -d "${DB_NAME}" -tAc "SELECT current_setting('server_version');" | tr -d '\r')
    HAS_FLYWAY=$(docker exec "${CONTAINER_NAME}" psql -U "${DB_USER}" -d "${DB_NAME}" -tAc "SELECT COALESCE(to_regclass('public.flyway_schema_history')::text, '');" | tr -d '\r')
    if [ "${HAS_FLYWAY}" = "flyway_schema_history" ]; then
        FLYWAY_LATEST=$(docker exec "${CONTAINER_NAME}" psql -U "${DB_USER}" -d "${DB_NAME}" -tAc "SELECT COALESCE((SELECT version FROM flyway_schema_history WHERE success = TRUE ORDER BY installed_rank DESC LIMIT 1), 'none');" | tr -d '\r')
        FLYWAY_COUNT=$(docker exec "${CONTAINER_NAME}" psql -U "${DB_USER}" -d "${DB_NAME}" -tAc "SELECT COUNT(*)::text FROM flyway_schema_history WHERE success = TRUE;" | tr -d '\r')
    else
        FLYWAY_LATEST="unmanaged"
        FLYWAY_COUNT="0"
    fi
else
    if [ "${ALLOW_DIRECT_HOST_BACKUP:-false}" != "true" ]; then
        echo "ERROR: Docker container '${CONTAINER_NAME}' is not running (set ALLOW_DIRECT_HOST_BACKUP=true only for direct host pg_dump)." >&2
        exit 1
    fi
    echo "  Container ${CONTAINER_NAME} not found. Executing direct host pg_dump..."
    pg_dump -h "${PG_HOST:-localhost}" -p "${PG_PORT:-5432}" -U "${DB_USER}" -d "${DB_NAME}" -Fc --no-password -f "${STAGING_PATH}"
    if [ "${BACKUP_VERIFY}" = "true" ]; then
        pg_restore -l "${STAGING_PATH}" >/dev/null
        pg_restore -f /dev/null "${STAGING_PATH}"
    fi
    PG_VERSION=$(psql -h "${PG_HOST:-localhost}" -p "${PG_PORT:-5432}" -U "${DB_USER}" -d "${DB_NAME}" -tAc "SELECT current_setting('server_version');" | tr -d '\r')
    HAS_FLYWAY=$(psql -h "${PG_HOST:-localhost}" -p "${PG_PORT:-5432}" -U "${DB_USER}" -d "${DB_NAME}" -tAc "SELECT COALESCE(to_regclass('public.flyway_schema_history')::text, '');" | tr -d '\r')
    if [ "${HAS_FLYWAY}" = "flyway_schema_history" ]; then
        FLYWAY_LATEST=$(psql -h "${PG_HOST:-localhost}" -p "${PG_PORT:-5432}" -U "${DB_USER}" -d "${DB_NAME}" -tAc "SELECT COALESCE((SELECT version FROM flyway_schema_history WHERE success = TRUE ORDER BY installed_rank DESC LIMIT 1), 'none');" | tr -d '\r')
        FLYWAY_COUNT=$(psql -h "${PG_HOST:-localhost}" -p "${PG_PORT:-5432}" -U "${DB_USER}" -d "${DB_NAME}" -tAc "SELECT COUNT(*)::text FROM flyway_schema_history WHERE success = TRUE;" | tr -d '\r')
    else
        FLYWAY_LATEST="unmanaged"
        FLYWAY_COUNT="0"
    fi
fi

if [ ! -s "${STAGING_PATH}" ]; then
    echo "ERROR: Backup failed! Staged archive is empty or missing: ${STAGING_PATH}" >&2
    exit 1
fi

if command -v sha256sum >/dev/null 2>&1; then
    HASH_HEX=$(sha256sum "${STAGING_PATH}" | awk '{print tolower($1)}')
else
    HASH_HEX=$(shasum -a 256 "${STAGING_PATH}" | awk '{print tolower($1)}')
fi

mv -f "${STAGING_PATH}" "${TARGET_PATH}"
printf "%s  %s\n" "${HASH_HEX}" "$(basename "${TARGET_PATH}")" > "${SHA_PATH}"

END_NS=$(date +%s)
DURATION_SEC=$((END_NS - START_NS))
SIZE_BYTES=$(wc -c < "${TARGET_PATH}" | tr -d ' \r')
CREATED_UTC=$(date -u +"%Y-%m-%dT%H:%M:%SZ")

cat > "${META_PATH}" <<EOF
{
  "archive": "$(basename "${TARGET_PATH}")",
  "format": "pg_dump_custom",
  "createdAtUtc": "${CREATED_UTC}",
  "container": "${CONTAINER_NAME}",
  "database": "${DB_NAME}",
  "dumpRole": "${DB_USER}",
  "pgVersion": "${PG_VERSION}",
  "flywayLatest": "${FLYWAY_LATEST}",
  "flywayAppliedCount": ${FLYWAY_COUNT:-0},
  "sizeBytes": ${SIZE_BYTES},
  "sha256": "${HASH_HEX}",
  "integrityVerified": ${BACKUP_VERIFY},
  "durationSeconds": ${DURATION_SEC}
}
EOF

FILE_SIZE=$(du -h "${TARGET_PATH}" | cut -f1)
echo "[$(date -u +"%Y-%m-%dT%H:%M:%SZ")] Backup completed successfully (${FILE_SIZE}, ${DURATION_SEC}s, sha256: ${HASH_HEX:0:12}...)!"
echo "  Saved archive : ${TARGET_PATH}"
echo "  Checksum file : ${SHA_PATH}"
echo "  Metadata file : ${META_PATH}"

if [ "${RETENTION_DAYS}" -gt 0 ]; then
    echo "  Pruning backups older than ${RETENTION_DAYS} days in ${BACKUP_DIR_ABS}..."
    while IFS= read -r old_dump; do
        rm -f "${old_dump}" "${old_dump}.sha256" "${old_dump}.meta.json" || true
    done < <(find "${BACKUP_DIR_ABS}" -maxdepth 1 -regextype posix-extended -regex ".*/${BACKUP_PREFIX}_[0-9]{8}_[0-9]{6}(_[0-9]+)?\.dump" -type f -mtime "+${RETENTION_DAYS}")
fi

echo "[$(date -u +"%Y-%m-%dT%H:%M:%SZ")] Backup workflow finished."
