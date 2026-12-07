#!/usr/bin/env bash
# ==============================================================================
# STOCKGUARD — PostgreSQL Database Restore Script (Bash / M8-E Hardened)
# ==============================================================================
# Usage:
#   ./scripts/restore-db.sh <backup-file.dump> <target-database-name> [--force] [--clean] [--dr-test] [--verify-only] [--allow-legacy-no-checksum] [--container <name>]
# ==============================================================================

set -euo pipefail

if [ "$#" -lt 2 ]; then
    echo "ERROR: Backup file and target database parameters are mandatory." >&2
    echo "Usage: $0 <backup-file.dump> <target-database-name> [--force] [--clean] [--dr-test] [--verify-only] [--allow-legacy-no-checksum] [--container <name>]" >&2
    exit 1
fi

BACKUP_FILE="$1"
TARGET_DB="$2"
shift 2

FORCE_FLAG="false"
CLEAN_FLAG="false"
DR_TEST_FLAG="${DR_TEST_ONLY:-0}"
VERIFY_ONLY="false"
ALLOW_LEGACY_NO_CHECKSUM="false"
CONTAINER_NAME="${PG_CONTAINER_NAME:-stockguard-postgres}"
DB_USER="${POSTGRES_USER:-postgres}"
OWNER_USER="${OWNER_DB_USER:-stockguard_owner}"
APP_USER="${APP_DB_USER:-stockguard_app}"
ACTIVE_DB="${POSTGRES_DB:-stockguard}"

while [ "$#" -gt 0 ]; do
    case "$1" in
        --force) FORCE_FLAG="true" ;;
        --clean) CLEAN_FLAG="true" ;;
        --dr-test) DR_TEST_FLAG="1" ;;
        --verify-only) VERIFY_ONLY="true" ;;
        --allow-legacy-no-checksum) ALLOW_LEGACY_NO_CHECKSUM="true" ;;
        --container)
            shift
            [ "$#" -gt 0 ] || { echo "ERROR: --container requires a value." >&2; exit 1; }
            CONTAINER_NAME="$1"
            ;;
        *)
            echo "ERROR: Unknown option '$1'." >&2
            exit 1
            ;;
    esac
    shift
done

validate_identifier() {
    local identifier="$1"
    local label="$2"
    if [[ ! "${identifier}" =~ ^[a-zA-Z_][a-zA-Z0-9_]*$ ]]; then
        echo "ERROR: Invalid ${label} '${identifier}'. Only letters, digits, and underscores starting with a letter/underscore are permitted." >&2
        exit 1
    fi
}

if [ ! -f "${BACKUP_FILE}" ] || [ ! -s "${BACKUP_FILE}" ]; then
    echo "ERROR: Backup file is missing or empty: ${BACKUP_FILE}" >&2
    exit 1
fi

if [ "${VERIFY_ONLY}" != "true" ]; then
    validate_identifier "${TARGET_DB}" "target database"
fi
validate_identifier "${DB_USER}" "POSTGRES_USER"
validate_identifier "${OWNER_USER}" "OWNER_DB_USER"
validate_identifier "${APP_USER}" "APP_DB_USER"

if [ "${OWNER_USER}" = "${APP_USER}" ] || [ "${OWNER_USER}" = "${DB_USER}" ] || [ "${APP_USER}" = "${DB_USER}" ]; then
    echo "ERROR: ADR-002 violation: POSTGRES_USER, OWNER_DB_USER, and APP_DB_USER must be distinct roles." >&2
    exit 1
fi

# 1. Explicit SHA-256 checksum policy before touching Docker/PostgreSQL
SHA_SIDECAR="${BACKUP_FILE}.sha256"
META_SIDECAR="${BACKUP_FILE}.meta.json"
if [ -f "${SHA_SIDECAR}" ]; then
    EXPECTED_HASH=$(head -n 1 "${SHA_SIDECAR}" | tr -d '\r' | awk '{print tolower($1)}')
    if [[ ! "${EXPECTED_HASH}" =~ ^[0-9a-f]{64}$ ]]; then
        echo "ERROR: Invalid SHA-256 sidecar format in '${SHA_SIDECAR}'." >&2
        exit 1
    fi
    if command -v sha256sum >/dev/null 2>&1; then
        ACTUAL_HASH=$(sha256sum "${BACKUP_FILE}" | awk '{print tolower($1)}')
    else
        ACTUAL_HASH=$(shasum -a 256 "${BACKUP_FILE}" | awk '{print tolower($1)}')
    fi
    if [ "${EXPECTED_HASH}" != "${ACTUAL_HASH}" ]; then
        echo "ERROR: Backup checksum mismatch for '${BACKUP_FILE}'! Expected ${EXPECTED_HASH}, got ${ACTUAL_HASH}." >&2
        exit 1
    fi
    echo "  SHA-256 sidecar verified (${ACTUAL_HASH:0:12}...)."
elif [ -f "${META_SIDECAR}" ]; then
    echo "ERROR: Incomplete backup artifact set: found '${META_SIDECAR}' without required '${SHA_SIDECAR}'." >&2
    exit 1
elif [ "${ALLOW_LEGACY_NO_CHECKSUM}" = "true" ]; then
    echo "  WARNING: No .sha256 or .meta.json sidecar found; proceeding under explicit --allow-legacy-no-checksum compatibility override." >&2
else
    echo "ERROR: Missing required SHA-256 checksum sidecar '${SHA_SIDECAR}'. Refusing unverified restore by default (pass --allow-legacy-no-checksum only for pre-M8-E legacy archives without sidecars)." >&2
    exit 1
fi

if ! docker ps --format '{{.Names}}' | tr -d '\r' | grep -Eq "^${CONTAINER_NAME}\$"; then
    echo "ERROR: Target Docker container '${CONTAINER_NAME}' is not running." >&2
    exit 1
fi

# 2. Inspect actual target container identity (volumes, networks, Compose labels, POSTGRES_DB)
COMPOSE_PROJECT=$(docker inspect -f '{{index .Config.Labels "com.docker.compose.project"}}' "${CONTAINER_NAME}" 2>/dev/null | tr -d '\r' || true)
MOUNT_INFO=$(docker inspect -f '{{range .Mounts}}{{.Name}}|{{.Source}} {{end}}' "${CONTAINER_NAME}" 2>/dev/null | tr -d '\r' || true)
NET_INFO=$(docker inspect -f '{{range $k, $v := .NetworkSettings.Networks}}{{$k}} {{end}}' "${CONTAINER_NAME}" 2>/dev/null | tr -d '\r' || true)
CONTAINER_PG_DB=$(docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "${CONTAINER_NAME}" 2>/dev/null | tr -d '\r' | sed -n 's/^POSTGRES_DB=//p' | head -n 1 || true)

IS_PERSISTENT_ENV="false"
if [ "${CONTAINER_NAME}" = "stockguard-postgres" ] || [ "${CONTAINER_NAME}" = "stockguard-staging-postgres" ]; then
    IS_PERSISTENT_ENV="true"
elif [ "${COMPOSE_PROJECT}" = "stockguard" ] || [ "${COMPOSE_PROJECT}" = "stockguard-prod" ] || [ "${COMPOSE_PROJECT}" = "stockguard-staging" ]; then
    IS_PERSISTENT_ENV="true"
elif echo "${MOUNT_INFO}" | grep -Eq 'stockguard-postgres-data|stockguard-staging-postgres-data|stockguard_postgres_data'; then
    IS_PERSISTENT_ENV="true"
elif echo "${NET_INFO}" | grep -Eq '(^| )(stockguard-app-db|stockguard-public|stockguard-monitoring|stockguard-staging-[^ ]+)( |$)'; then
    IS_PERSISTENT_ENV="true"
fi

if [ "${DR_TEST_FLAG}" = "1" ] || [ "${E2E_MODE:-0}" = "1" ]; then
    if [[ ! "${CONTAINER_NAME}" =~ ^stockguard-(e2e|dr|restore|test)-[a-zA-Z0-9_-]+$ ]]; then
        echo "ERROR: Refusing restore in DR/E2E test mode against non-disposable container '${CONTAINER_NAME}'." >&2
        exit 1
    fi
    if [ "${IS_PERSISTENT_ENV}" = "true" ]; then
        echo "ERROR: Refusing restore in DR/E2E test mode: container '${CONTAINER_NAME}' is linked to persistent production/staging volumes, networks, or Compose project ('${COMPOSE_PROJECT}')." >&2
        exit 1
    fi
fi

if [ "${VERIFY_ONLY}" != "true" ]; then
    REQUIRES_FORCE="false"
    if [ "${TARGET_DB}" = "stockguard" ] || [ "${TARGET_DB}" = "${ACTIVE_DB}" ] || { [ -n "${CONTAINER_PG_DB}" ] && [ "${TARGET_DB}" = "${CONTAINER_PG_DB}" ]; } || [ "${IS_PERSISTENT_ENV}" = "true" ]; then
        REQUIRES_FORCE="true"
    fi
    if [ "${REQUIRES_FORCE}" = "true" ]; then
        if [ "${FORCE_FLAG}" != "true" ]; then
            if [ -t 0 ]; then
                echo "WARNING: Target database '${TARGET_DB}' on '${CONTAINER_NAME}' is a protected active/persistent target!" >&2
                read -r -p "Type 'OVERWRITE' to proceed with restoring into '${TARGET_DB}': " CONFIRMATION
                if [ "${CONFIRMATION}" != "OVERWRITE" ]; then
                    echo "Restoration aborted by operator." >&2
                    exit 1
                fi
            else
                echo "ERROR: Refusing non-interactive restore into protected active/persistent database '${TARGET_DB}' on '${CONTAINER_NAME}' without '--force'." >&2
                exit 1
            fi
        else
            echo "WARNING: Restoring directly into active database '${TARGET_DB}' on '${CONTAINER_NAME}' with explicit --force flag."
        fi
    fi
fi

START_TS=$(date +%s)
RUN_SUFFIX="$$_$(date +%s)"
CONTAINER_TEMP="/tmp/restore_${RUN_SUFFIX}_$(basename "${BACKUP_FILE}")"
CREATED_NEW_DB="false"

cleanup() {
    local exit_code=$?
    docker exec "${CONTAINER_NAME}" rm -f "${CONTAINER_TEMP}" >/dev/null 2>&1 || true
    if [ "${exit_code}" -ne 0 ] && [ "${CREATED_NEW_DB}" = "true" ]; then
        echo "  Cleaning up failed newly created database '${TARGET_DB}'..." >&2
        docker exec "${CONTAINER_NAME}" dropdb -U "${DB_USER}" --if-exists "${TARGET_DB}" >/dev/null 2>&1 || true
    fi
    exit "${exit_code}"
}
trap cleanup EXIT INT TERM

echo "[$(date -u +"%Y-%m-%dT%H:%M:%SZ")] Initiating StockGuard database restore..."
echo "  Backup Source   : ${BACKUP_FILE}"
echo "  Target Database : $([ "${VERIFY_ONLY}" = "true" ] && echo '<verify-only>' || echo "${TARGET_DB}")"
echo "  Container       : ${CONTAINER_NAME}"

docker exec "${CONTAINER_NAME}" pg_isready -U "${DB_USER}" -d postgres >/dev/null
docker exec -i "${CONTAINER_NAME}" sh -c "cat > \"${CONTAINER_TEMP}\"" < "${BACKUP_FILE}"

echo "  Validating backup archive integrity (TOC + compressed stream decompression)..."
docker exec "${CONTAINER_NAME}" sh -c "pg_restore -l \"${CONTAINER_TEMP}\" >/dev/null && pg_restore -f /dev/null \"${CONTAINER_TEMP}\""

if [ "${VERIFY_ONLY}" = "true" ]; then
    ELAPSED=$(($(date +%s) - START_TS))
    echo "[$(date -u +"%Y-%m-%dT%H:%M:%SZ")] Backup integrity verified cleanly in ${ELAPSED}s (no database changes made)."
    exit 0
fi

# Prerequisites: superuser role & StockGuard dual roles
IS_SUPER=$(docker exec "${CONTAINER_NAME}" psql -U "${DB_USER}" -d postgres -tAc "SELECT rolsuper::text FROM pg_roles WHERE rolname = '${DB_USER}'" | tr -d '\r')
if [ "${IS_SUPER}" != "true" ] && [ "${IS_SUPER}" != "t" ]; then
    echo "ERROR: Insufficient privileges: restore role '${DB_USER}' must be a superuser to restore and assign '${OWNER_USER}'/'${APP_USER}' ownership." >&2
    exit 1
fi

OWNER_EXISTS=$(docker exec "${CONTAINER_NAME}" psql -U "${DB_USER}" -d postgres -tAc "SELECT 1 FROM pg_roles WHERE rolname = '${OWNER_USER}'" | tr -d '\r')
APP_EXISTS=$(docker exec "${CONTAINER_NAME}" psql -U "${DB_USER}" -d postgres -tAc "SELECT 1 FROM pg_roles WHERE rolname = '${APP_USER}'" | tr -d '\r')
if [ "${OWNER_EXISTS}" != "1" ] || [ "${APP_EXISTS}" != "1" ]; then
    echo "ERROR: Missing required StockGuard database roles ('${OWNER_USER}'=${OWNER_EXISTS}, '${APP_USER}'=${APP_EXISTS}). Run backend/init-db/01-init-roles.sh first." >&2
    exit 1
fi

DB_EXISTS=$(docker exec "${CONTAINER_NAME}" psql -U "${DB_USER}" -d postgres -tAc "SELECT 1 FROM pg_database WHERE datname='${TARGET_DB}'" | tr -d '\r')
USE_CLEAN="false"

if [ "${DB_EXISTS}" != "1" ]; then
    echo "  Creating fresh target database '${TARGET_DB}'..."
    docker exec "${CONTAINER_NAME}" createdb -U "${DB_USER}" "${TARGET_DB}"
    CREATED_NEW_DB="true"
else
    ACTIVE_SESSIONS=$(docker exec "${CONTAINER_NAME}" psql -U "${DB_USER}" -d postgres -tAc "SELECT COUNT(*) FROM pg_stat_activity WHERE datname='${TARGET_DB}' AND pid <> pg_backend_pid()" | tr -d '\r')
    if [ "${ACTIVE_SESSIONS}" -gt 0 ]; then
        echo "ERROR: Target database '${TARGET_DB}' has ${ACTIVE_SESSIONS} active session(s). Stop application containers before restoring." >&2
        exit 1
    fi
    EXISTING_TABLES=$(docker exec "${CONTAINER_NAME}" psql -U "${DB_USER}" -d "${TARGET_DB}" -tAc "SELECT COUNT(*) FROM pg_tables WHERE schemaname='public'" | tr -d '\r')
    if [ "${EXISTING_TABLES}" -gt 0 ]; then
        if [ "${CLEAN_FLAG}" != "true" ] && [ "${FORCE_FLAG}" != "true" ]; then
            echo "ERROR: Target database '${TARGET_DB}' already contains ${EXISTING_TABLES} table(s). Pass --clean or --force to replace existing objects atomically." >&2
            exit 1
        fi
        USE_CLEAN="true"
    fi
fi

docker exec -i -e "TARGET_DB=${TARGET_DB}" -e "OWNER_USER=${OWNER_USER}" "${CONTAINER_NAME}" psql -v ON_ERROR_STOP=1 -U "${DB_USER}" -d "${TARGET_DB}" >/dev/null <<'EOSQL'
\getenv db_name TARGET_DB
\getenv owner_user OWNER_USER
GRANT ALL PRIVILEGES ON DATABASE :"db_name" TO :"owner_user";
GRANT ALL ON SCHEMA public TO :"owner_user";
EOSQL

RESTORE_ARGS=(-U "${DB_USER}" -d "${TARGET_DB}" --single-transaction --exit-on-error --no-owner)
if [ "${USE_CLEAN}" = "true" ]; then
    RESTORE_ARGS+=(--clean --if-exists)
fi
RESTORE_ARGS+=("${CONTAINER_TEMP}")

echo "  Executing atomic pg_restore into '${TARGET_DB}'..."
docker exec "${CONTAINER_NAME}" pg_restore "${RESTORE_ARGS[@]}"

echo "  Normalizing ADR-002 dual-role ownership (${OWNER_USER}) and least-privilege DML grants (${APP_USER})..."
docker exec -i -e "TARGET_DB=${TARGET_DB}" -e "ADMIN_USER=${DB_USER}" -e "OWNER_USER=${OWNER_USER}" -e "APP_USER=${APP_USER}" "${CONTAINER_NAME}" psql -v ON_ERROR_STOP=1 -U "${DB_USER}" -d "${TARGET_DB}" >/dev/null <<'EOSQL'
\set QUIET 1
\getenv db_name TARGET_DB
\getenv admin_user ADMIN_USER
\getenv owner_user OWNER_USER
\getenv app_user APP_USER

BEGIN;
SELECT set_config('stockguard.owner_user', :'owner_user', true) \g /dev/null

DO $stockguard_restore_roles$
DECLARE
    v_owner TEXT := current_setting('stockguard.owner_user');
    rec RECORD;
BEGIN
    FOR rec IN
        SELECT c.relname, c.relkind
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public'
          AND c.relkind IN ('r', 'p', 'v', 'm', 'S')
          AND NOT EXISTS (SELECT 1 FROM pg_depend d WHERE d.objid = c.oid AND d.deptype = 'e')
    LOOP
        IF rec.relkind IN ('r', 'p') THEN
            EXECUTE format('ALTER TABLE public.%I OWNER TO %I', rec.relname, v_owner);
        ELSIF rec.relkind = 'v' THEN
            EXECUTE format('ALTER VIEW public.%I OWNER TO %I', rec.relname, v_owner);
        ELSIF rec.relkind = 'm' THEN
            EXECUTE format('ALTER MATERIALIZED VIEW public.%I OWNER TO %I', rec.relname, v_owner);
        ELSIF rec.relkind = 'S' THEN
            EXECUTE format('ALTER SEQUENCE public.%I OWNER TO %I', rec.relname, v_owner);
        END IF;
    END LOOP;

    FOR rec IN
        SELECT p.oid::regprocedure AS fn_sig
        FROM pg_proc p
        JOIN pg_namespace n ON n.oid = p.pronamespace
        WHERE n.nspname = 'public'
          AND NOT EXISTS (SELECT 1 FROM pg_depend d WHERE d.objid = p.oid AND d.deptype = 'e')
    LOOP
        EXECUTE format('ALTER FUNCTION %s OWNER TO %I', rec.fn_sig, v_owner);
    END LOOP;
END $stockguard_restore_roles$;

GRANT ALL PRIVILEGES ON DATABASE :"db_name" TO :"owner_user";
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
REVOKE CREATE ON SCHEMA public FROM :"app_user";
GRANT ALL ON SCHEMA public TO :"owner_user";
GRANT USAGE ON SCHEMA public TO :"app_user";
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO :"app_user";
GRANT USAGE, SELECT, UPDATE ON ALL SEQUENCES IN SCHEMA public TO :"app_user";
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA public TO :"app_user";

ALTER DEFAULT PRIVILEGES FOR ROLE :"owner_user" IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO :"app_user";
ALTER DEFAULT PRIVILEGES FOR ROLE :"owner_user" IN SCHEMA public
    GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO :"app_user";
ALTER DEFAULT PRIVILEGES FOR ROLE :"admin_user" IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO :"app_user";
ALTER DEFAULT PRIVILEGES FOR ROLE :"admin_user" IN SCHEMA public
    GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO :"app_user";
COMMIT;
EOSQL

TABLE_COUNT=$(docker exec "${CONTAINER_NAME}" psql -U "${DB_USER}" -d "${TARGET_DB}" -tAc "SELECT COUNT(*) FROM pg_tables WHERE schemaname='public'" | tr -d '\r')
TRIGGER_COUNT=$(docker exec "${CONTAINER_NAME}" psql -U "${DB_USER}" -d "${TARGET_DB}" -tAc "SELECT COUNT(*) FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname='public' AND NOT t.tgisinternal" | tr -d '\r')
ELAPSED=$(($(date +%s) - START_TS))

echo "[$(date -u +"%Y-%m-%dT%H:%M:%SZ")] Database restore completed successfully for '${TARGET_DB}' in ${ELAPSED}s (tables=${TABLE_COUNT}, triggers=${TRIGGER_COUNT})!"
