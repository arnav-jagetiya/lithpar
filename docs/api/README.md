# STOCKGUARD OpenAPI 3.1 Contract

- Authoritative specification: [openapi.yaml](openapi.yaml)
- Generator & customizer: `com.stockguard.shared.openapi.StockGuardOpenApiConfig`
- Verification & drift gate: `com.stockguard.openapi.OpenApiContractTest`

## Security Policy

Runtime Swagger / `/v3/api-docs` HTTP endpoints are **disabled** (`springdoc.api-docs.enabled: false` in `backend/src/main/resources/application.yml`) and denied by `SecurityConfig` (`.anyRequest().denyAll()`). Contract generation runs strictly inside an offline/Testcontainers test harness without exposing documentation endpoints in production.

## Reproducible Commands

Verify zero contract drift against live Spring MVC controllers and DTO serializers:

```powershell
cd backend
.\mvnw.cmd test "-Dtest=OpenApiContractTest" -B
```

Regenerate `docs/api/openapi.yaml` after controller, DTO, header, or security-contract changes:

```powershell
cd backend
.\mvnw.cmd test "-Dtest=OpenApiContractTest" "-Dstockguard.openapi.write=true" -B
```
