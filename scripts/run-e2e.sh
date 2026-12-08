#!/usr/bin/env bash
set -euo pipefail

# ==============================================================================
# STOCKGUARD — Disposable M8-D Playwright E2E Runner (Bash)
# ==============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "${REPO_ROOT}"

KEEP_STACK=0
NO_BUILD=0
PW_ARGS=()

for arg in "$@"; do
  case "${arg}" in
    --keep-stack) KEEP_STACK=1 ;;
    --no-build) NO_BUILD=1 ;;
    *) PW_ARGS+=("${arg}") ;;
  esac
done

ENV_FILE="${REPO_ROOT}/.env.e2e"
if [[ ! -f "${ENV_FILE}" ]]; then
  echo "Generating gitignored ephemeral .env.e2e..."
  PG_PASS="$(openssl rand -base64 24)"
  APP_PASS="$(openssl rand -base64 24)"
  OWNER_PASS="$(openssl rand -base64 24)"
  JWT_SECRET="$(openssl rand -base64 48)"
  ADMIN_PASS="SgE2eBoot!$(openssl rand -hex 12)"
  SCRAPER_PASS="$(openssl rand -base64 24)"

  sed \
    -e "s|replace-with-ephemeral-e2e-postgres-password|${PG_PASS}|g" \
    -e "s|replace-with-ephemeral-e2e-app-password|${APP_PASS}|g" \
    -e "s|replace-with-ephemeral-e2e-owner-password|${OWNER_PASS}|g" \
    -e "s|replace-with-ephemeral-base64-jwt-secret-min-32-bytes|${JWT_SECRET}|g" \
    -e "s|replace-with-ephemeral-e2e-admin-password|${ADMIN_PASS}|g" \
    -e "s|replace-with-ephemeral-e2e-scraper-secret|${SCRAPER_PASS}|g" \
    "${REPO_ROOT}/.env.e2e.example" > "${ENV_FILE}"
  chmod 600 "${ENV_FILE}"
fi

SSL_DIR="${REPO_ROOT}/nginx/ssl-e2e"
SSL_DIR="${SSL_DIR}" "${REPO_ROOT}/scripts/generate-dev-certs.sh" --force --reuse-valid

COMPOSE_CMD=(docker compose -p stockguard-e2e -f docker-compose.prod.yml -f docker-compose.e2e.yml --env-file "${ENV_FILE}")

sanitize_nginx_logs() {
  sed -E \
    -e '/\|[[:space:]]*[^[:space:]]+[[:space:]]+-[[:space:]]+[^[:space:]]+[[:space:]]+\[/ s/"[^"]*"/"[redacted]"/g' \
    -e 's/((request|upstream|referrer|host|header): )"[^"]*"/\1"[redacted]"/g'
}

cleanup() {
  local exit_code=$?
  local web_container_id
  cd "${REPO_ROOT}"
  if [[ "${exit_code}" -ne 0 ]]; then
    echo "Collecting disposable stack failure diagnostics..."
    "${COMPOSE_CMD[@]}" ps -a || true
    "${COMPOSE_CMD[@]}" logs --no-color --tail=200 nginx 2>&1 | sanitize_nginx_logs || true
    web_container_id="$("${COMPOSE_CMD[@]}" ps -a -q nginx)" || true
    if [[ -n "${web_container_id}" ]]; then
      docker inspect --format '{{json .State.Health}}' "${web_container_id}" || true
    else
      echo "No nginx container found for the current Compose project; skipping health inspection."
    fi
  fi
  if [[ "${KEEP_STACK}" -eq 0 ]]; then
    echo "Tearing down disposable stockguard-e2e containers and volumes..."
    "${COMPOSE_CMD[@]}" down -v --remove-orphans || true
  fi
  return "${exit_code}"
}
trap cleanup EXIT

UP_ARGS=(up -d --wait)
if [[ "${NO_BUILD}" -eq 0 ]]; then
  UP_ARGS+=(--build)
fi

"${COMPOSE_CMD[@]}" "${UP_ARGS[@]}"

cd "${REPO_ROOT}/frontend"
set +e
npx playwright test --config=playwright.config.ts "${PW_ARGS[@]}"
TEST_EXIT=$?
set -e

if [[ -f "test-results/e2e-results.json" ]]; then
  node e2e/support/sanitize-e2e-report.mjs test-results/e2e-results.json test-results/e2e-summary.json || true
fi

exit "${TEST_EXIT}"
