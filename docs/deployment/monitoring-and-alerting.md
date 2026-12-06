# STOCKGUARD — Prometheus Metrics, SLIs & Alerting Specification

**Document Version:** 1.1.0  
**Status:** Authoritative  
**Reference ADR:** ADR-014 (Observability, Prometheus Metrics, and Security)  

---

## 1. Observability Architecture

STOCKGUARD exposes operational metrics via Spring Boot Actuator and Micrometer on an isolated management port (`8081`) bound strictly to the internal monitoring interface (`MANAGEMENT_ADDRESS`: `172.30.0.10` in production, `172.31.0.10` in staging) rather than `0.0.0.0`. Prometheus (`prom/prometheus:v2.51.0`) scrapes `/actuator/prometheus` over the dedicated internal bridge network `stockguard-monitoring` using HTTP Basic Authentication (`ROLE_MONITORING`), evaluates alerting rules in [prometheus/alerts.yml](../../prometheus/alerts.yml), and dispatches firing alerts to Alertmanager (`prom/alertmanager:v0.27.0`) at `alertmanager:9093`.

Management endpoints (`8081`) are unreachable at the TCP layer from both `stockguard-public` (Nginx) and `stockguard-app-db` (PostgreSQL). Actuator (`/actuator/**`) and OpenAPI (`/v3/api-docs*`) paths are also blocked with `404` at the public Nginx reverse proxy ([frontend/nginx.conf](../../frontend/nginx.conf)), and neither `9090` (Prometheus) nor `9093` (Alertmanager) publishes ports to the host.

---

## 2. Micrometer & Runtime Metrics Catalog

Actual Prometheus exposition series verified live against `/actuator/prometheus` (`StockGuardMetrics.java`, Micrometer, Spring Boot Actuator):

### A. Business & Data-Integrity Metrics (`StockGuardMetrics`)
1. `stockguard_reconciliation_executions_total{status="SUCCESS|FAILURE"}` (Counter): Total reconciliation sweeps executed.
2. `stockguard_reconciliation_duration_seconds_{count,sum,max}{status="SUCCESS|FAILURE"}` (Timer): Reconciliation sweep execution latency distribution.
3. `stockguard_reconciliation_org_executions_total{status="SUCCESS|FAILURE"}` (Counter): Per-organization reconciliation sweeps executed.
4. `stockguard_reconciliation_org_failures_total` (Counter): Per-organization reconciliation execution failures.
5. `stockguard_reconciliation_lock_skipped_total` (Counter): Sweeps skipped due to PostgreSQL advisory lock contention.
6. `stockguard_reconciliation_discrepancies_detected_total{discrepancy_type="DELTA_MISMATCH|MISSING_BALANCE_ROW|MISSING_LEDGER_ENTRIES"}` (Counter): Cumulative discrepancies identified during sweeps.
7. `stockguard_reconciliation_discrepancies_active{status="OPEN|ACKNOWLEDGED|INVESTIGATING"}` (Gauge): Current count of unresolved discrepancies across tenants.
8. `stockguard_reservations_total` (Counter, registered from Micrometer `stockguard.reservations.created.total`): Cumulative stock reservations created.
9. `stockguard_reservations_expired_total{status="SUCCESS|FAILED"}` (Counter): Reservations processed by the expiration worker.
10. `stockguard_reservations_released_total` (Counter): Reservations explicitly released by operators.
11. `stockguard_reservations_consumed_total` (Counter): Reservations consumed during order fulfillment.
12. `stockguard_inventory_operations_total{operation_type,status="SUCCESS|FAILURE"}` (Counter, emitted lazily per inventory command): Inventory ledger operations processed (`OPENING_BALANCE`, `RECEIPT`, `ADJUSTMENT`, `TRANSFER`).
13. `stockguard_auth_failures_total{reason="bad_credentials|token_expired|replay_detected"}` (Counter): Authentication failures by normalized reason tag.
14. `stockguard_db_deadlock_retries_total` (Counter): Transaction retries triggered by PostgreSQL deadlocks or serialization failures (`40P01` / `40001`).

### B. Runtime & Infrastructure Metrics
15. `http_server_requests_seconds_{count,sum,max,bucket}` (Timer with explicit SLO buckets `50ms, 100ms, 250ms, 500ms, 1s, 2s, 5s` + `+Inf` configured in `backend/src/main/resources/application.yml`): HTTP request count, total duration, and latency buckets across endpoints.
16. `hikaricp_connections_active{pool="StockGuardProdHikariPool"}` & `hikaricp_connections_max{pool="StockGuardProdHikariPool"}` (Gauges): Database connection pool utilization (`StockGuardProdHikariPool` under `prod` profile).
17. `jvm_memory_used_bytes{area="heap"}` & `jvm_memory_max_bytes{area="heap"}` (Gauges): JVM heap utilization by pool (`Eden Space`, `Survivor Space`, `Tenured Gen`).
18. `process_uptime_seconds` (Gauge): Backend container uptime.

---

## 3. Production Alerting Rules & SLIs

Alerting rules in [prometheus/alerts.yml](../../prometheus/alerts.yml) (`promtool check rules` verified):

| Alert Name | SLI Target | Prometheus Expression | Duration | Severity |
| :--- | :--- | :--- | :--- | :--- |
| `StockGuardServiceDown` | Availability = 100% | `up{job="stockguard"} == 0` | 1m | **Critical** |
| `HighHttp5xxErrorRate` | 5xx Rate < 1% | `(sum(rate(http_server_requests_seconds_count{status=~"5.."}[5m])) / sum(rate(http_server_requests_seconds_count[5m]))) * 100 > 1.0` | 3m | **Critical** |
| `HighP95Latency` | P95 Latency < 500ms | `histogram_quantile(0.95, sum(rate(http_server_requests_seconds_bucket[5m])) by (le)) > 0.500` | 5m | **Warning** |
| `HikariPoolSaturation` | Pool Usage < 80% | `(hikaricp_connections_active{pool="StockGuardProdHikariPool"} / hikaricp_connections_max{pool="StockGuardProdHikariPool"}) * 100 > 80.0` | 2m | **Warning** |
| `JvmHeapMemoryPressure` | Heap Usage < 85% | `(sum by (instance, job) (jvm_memory_used_bytes{area="heap"}) / sum by (instance, job) (jvm_memory_max_bytes{area="heap"})) * 100 > 85.0` | 3m | **Warning** |
| `ReconciliationDiscrepancyDetected` | Active Discrepancies = 0 | `sum(stockguard_reconciliation_discrepancies_active) > 0` | 1m | **Critical** |
| `ReservationExpirationFailed` | Expiration Failures = 0 | `rate(stockguard_reservations_expired_total{status="FAILED"}[5m]) > 0` | 1m | **Critical** |

---

## 4. Alertmanager Routing, Inhibition & Secrets

Alertmanager (`prom/alertmanager:v0.27.0`) runs exclusively on `stockguard-monitoring` configured by [prometheus/alertmanager.yml](../../prometheus/alertmanager.yml):

- **Severity Routing:**
  - `severity="critical"` routes to receiver `critical-webhook` (`group_wait: 5s`, `repeat_interval: 15m`).
  - `severity="warning"` routes to receiver `warning-webhook` (`group_wait: 30s`, `repeat_interval: 2h`).
- **Inhibition:** `StockGuardServiceDown` (`severity="critical"`) suppresses downstream `severity="warning"` alerts sharing the same `job` label.
- **Secret Injection:** Alertmanager `v0.27.0` does not expand `${VAR}` inside configuration YAML. [prometheus/alertmanager.yml](../../prometheus/alertmanager.yml) uses Alertmanager's native `url_file` pointing to `/etc/alertmanager/critical_webhook_url` and `/etc/alertmanager/warning_webhook_url`, mounted via Docker Compose secrets sourced from environment variables `ALERTMANAGER_CRITICAL_WEBHOOK_URL` and `ALERTMANAGER_WARNING_WEBHOOK_URL` outside Git.

### Verification Commands

```powershell
# 1. Validate alert rules and Prometheus configuration syntax
docker run --rm --entrypoint /bin/sh -v "${PWD}\prometheus:/etc/prometheus:ro" prom/prometheus:v2.51.0 -c "promtool check rules /etc/prometheus/alerts.yml"

# 2. Validate Alertmanager configuration syntax (with sample non-secret URL files)
docker run --rm --entrypoint /bin/sh -v "${PWD}\prometheus\alertmanager.yml:/tmp/am.yml:ro" prom/alertmanager:v0.27.0 -c "mkdir -p /etc/alertmanager && echo http://localhost:9099/c > /etc/alertmanager/critical_webhook_url && echo http://localhost:9099/w > /etc/alertmanager/warning_webhook_url && amtool check-config /tmp/am.yml"
```

*Note: Staging verification validated severity routing, webhook payload delivery, and inhibition using a disposable HTTP webhook receiver inside `stockguard-staging-monitoring`; delivery to external Slack/PagerDuty/Opsgenie endpoints requires configuring operator webhook URLs in production `.env`.*
