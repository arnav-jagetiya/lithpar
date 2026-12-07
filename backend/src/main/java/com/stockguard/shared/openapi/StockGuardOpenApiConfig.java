package com.stockguard.shared.openapi;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.stockguard.shared.jackson.QuantityPlainStringSerializer;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.SpecVersion;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springdoc.core.customizers.PropertyCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.method.HandlerMethod;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * OpenAPI 3.1 contract definition and Springdoc customizers matching StockGuard's live
 * Spring Security filters, decimal-string serialization, idempotency contract, and error envelopes.
 * <p>
 * Runtime exposure of {@code /v3/api-docs} remains disabled by default ({@code springdoc.api-docs.enabled=false});
 * reproducible generation and drift detection execute through automated contract verification tests.
 */
@Configuration
public class StockGuardOpenApiConfig {

    private static final String BEARER_AUTH = "BearerAuth";
    private static final String REFRESH_COOKIE_AUTH = "RefreshCookieAuth";
    private static final String ORG_HEADER_REF = "#/components/parameters/OrganizationHeader";
    private static final String IDEMPOTENCY_HEADER_REF = "#/components/parameters/IdempotencyKeyHeader";
    private static final String CSRF_HEADER_REF = "#/components/parameters/CsrfTokenHeader";
    private static final String ERROR_SCHEMA_REF = "#/components/schemas/ErrorResponse";

    private static final Set<String> PUBLIC_AUTH_PATHS = Set.of(
            "/api/auth/login",
            "/api/auth/register",
            "/api/auth/demo-login",
            "/api/auth/refresh"
    );

    private static final Set<String> CSRF_PROTECTED_AUTH_PATHS = Set.of(
            "/api/auth/refresh",
            "/api/auth/logout"
    );

    private static final Set<String> RATE_LIMITED_AUTH_PATHS = Set.of(
            "/api/auth/login",
            "/api/auth/register",
            "/api/auth/demo-login",
            "/api/auth/refresh"
    );

    private static final Set<String> ENTITY_REFERENCING_POST_PATHS = Set.of(
            "/api/orders",
            "/api/reservations",
            "/api/transfers",
            "/api/inventory/opening-balances",
            "/api/inventory/receipts",
            "/api/inventory/adjustments"
    );

    /**
     * Reusable plain-message response schema matching {@code Map.of("message", ...)} endpoints.
     */
    public record MessageResponse(String message) {}

    @Bean
    public OpenAPI stockGuardOpenApi() {
        Components components = new Components()
                .addSecuritySchemes(BEARER_AUTH, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("Stateless HS256 JWT access token issued by /api/auth/login, /api/auth/register, /api/auth/demo-login, or /api/auth/refresh."))
                .addSecuritySchemes(REFRESH_COOKIE_AUTH, new SecurityScheme()
                        .type(SecurityScheme.Type.APIKEY)
                        .in(SecurityScheme.In.COOKIE)
                        .name("__Secure-stockguard_refresh")
                        .description("Opaque single-use HttpOnly refresh token cookie (named 'stockguard_refresh' in local dev profile) consumed exclusively by /api/auth/refresh and /api/auth/logout."))
                .addParameters("OrganizationHeader", new Parameter()
                        .name("X-Organization-Id")
                        .in("header")
                        .required(true)
                        .description("Mandatory active tenant organization UUID verified by OrganizationContextFilter.")
                        .schema(new StringSchema().format("uuid"))
                        .example("9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d"))
                .addParameters("IdempotencyKeyHeader", new Parameter()
                        .name("Idempotency-Key")
                        .in("header")
                        .required(true)
                        .description("Mandatory 16-to-128-character non-blank string idempotency key (UUIDv4 recommended) scoped by (organization_id, principal_id, scope, key) with 7-day replay cache and 365-day 410 tombstone.")
                        .schema(new StringSchema().minLength(16).maxLength(128))
                        .example("a8098c1a-f86e-11da-bd1a-00112444be1e"))
                .addParameters("CsrfTokenHeader", new Parameter()
                        .name("X-StockGuard-CSRF")
                        .in("header")
                        .required(true)
                        .description("Anti-CSRF custom header required on cookie-authenticated auth endpoints (/api/auth/refresh, /api/auth/logout).")
                        .schema(new StringSchema()._enum(List.of("1", "true")))
                        .example("1"));

        return new OpenAPI()
                .info(new Info()
                        .title("LITHPAR Platform API")
                        .version("1.0.0")
                        .description("LITHPAR (internal platform core: STOCKGUARD) — Multi-tenant double-entry inventory integrity, order reservation, reconciliation, and audit REST API. Every movement. Accounted for."))
                .servers(List.of(new Server().url("/").description("LITHPAR API Root")))
                .components(components);
    }

    @Bean
    public PropertyCustomizer quantityPlainStringPropertyCustomizer() {
        return (Schema property, AnnotatedType type) -> {
            if (property == null || type == null) {
                return property;
            }
            if (hasQuantityPlainStringSerializer(type.getCtxAnnotations())) {
                String existingDescription = property.getDescription();
                StringSchema decimalStringSchema = new StringSchema();
                decimalStringSchema.setFormat("decimal");
                decimalStringSchema.setPattern("^-?(0|[1-9]\\d{0,14})(\\.\\d{1,4})?$");
                decimalStringSchema.setExample("12.5");
                decimalStringSchema.setNullable(property.getNullable());
                decimalStringSchema.setDescription(
                        existingDescription != null && !existingDescription.isBlank()
                                ? existingDescription
                                : "Canonical plain decimal string (NUMERIC(19,4), up to 15 integer digits and 4 fractional digits without scientific notation)."
                );
                return decimalStringSchema;
            }
            return property;
        };
    }

    @Bean
    public OperationCustomizer stockGuardOperationCustomizer() {
        return (Operation operation, HandlerMethod handlerMethod) -> {
            String path = resolveOperationPath(handlerMethod);
            stripPrincipalParameters(operation, handlerMethod);

            boolean isAuthPath = path.startsWith("/api/auth/");
            boolean isPublicAuth = PUBLIC_AUTH_PATHS.contains(path);

            // 1. Configure security requirements matching SecurityConfig
            if (isPublicAuth) {
                List<SecurityRequirement> security = new ArrayList<>();
                if ("/api/auth/refresh".equals(path)) {
                    security.add(new SecurityRequirement().addList(REFRESH_COOKIE_AUTH));
                }
                operation.setSecurity(security);
            } else {
                operation.setSecurity(new ArrayList<>(List.of(new SecurityRequirement().addList(BEARER_AUTH))));
            }

            // 2. Append authoritative @PreAuthorize permission requirement to description
            PreAuthorize preAuthorize = handlerMethod.getMethodAnnotation(PreAuthorize.class);
            if (preAuthorize != null) {
                String existingDesc = operation.getDescription() != null ? operation.getDescription().trim() : "";
                String rbacLine = "Required RBAC: `" + preAuthorize.value() + "`";
                if (!existingDesc.contains(rbacLine)) {
                    operation.setDescription(existingDesc.isEmpty() ? rbacLine : existingDesc + "\n\n" + rbacLine);
                }
            }

            // 3. Inject mandatory X-Organization-Id on all non-auth /api/** routes
            if (!isAuthPath) {
                upsertHeaderParameter(operation, "X-Organization-Id", ORG_HEADER_REF);
            } else if ("/api/auth/logout".equals(path)) {
                upsertOptionalOrgHeaderOnLogout(operation);
            }

            // 4. Enforce Idempotency-Key metadata as required when declared in controller method
            boolean hasIdempotencyHeader = hasRequestHeader(handlerMethod.getMethod(), "Idempotency-Key");
            if (hasIdempotencyHeader) {
                upsertHeaderParameter(operation, "Idempotency-Key", IDEMPOTENCY_HEADER_REF);
            }

            // 5. Inject X-StockGuard-CSRF on cookie-authenticated auth routes
            if (CSRF_PROTECTED_AUTH_PATHS.contains(path)) {
                upsertHeaderParameter(operation, "X-StockGuard-CSRF", CSRF_HEADER_REF);
            }

            // 6. Ensure standardized ErrorResponse contracts for security, validation, idempotency & conflicts
            String httpMethod = resolveHttpMethod(handlerMethod);
            boolean isReadOnlyGet = "GET".equals(httpMethod);
            ApiResponses responses = operation.getResponses() != null ? operation.getResponses() : new ApiResponses();
            ensureErrorResponse(responses, "400", "Validation error, missing mandatory header, or malformed JSON request");
            if (!"/api/auth/demo-login".equals(path) && !"/api/auth/register".equals(path)) {
                ensureErrorResponse(responses, "401", "Missing, expired, revoked, or invalid authentication credentials");
            }
            if (!isPublicAuth || "/api/auth/login".equals(path) || "/api/auth/register".equals(path)
                    || "/api/auth/demo-login".equals(path) || CSRF_PROTECTED_AUTH_PATHS.contains(path)) {
                ensureErrorResponse(responses, "403", "Insufficient permissions, cross-tenant denial, disabled public auth flow, CSRF failure, or read-only demo mutation block");
            }
            if ((path.contains("{") && !path.startsWith("/api/organizations/current/members/"))
                    || ("POST".equals(httpMethod) && ENTITY_REFERENCING_POST_PATHS.contains(path))) {
                ensureErrorResponse(responses, "404", "Target domain resource not found within organization boundary");
            }
            boolean supportsConflict = hasIdempotencyHeader
                    || "/api/auth/register".equals(path)
                    || (!isReadOnlyGet && (
                            (path.startsWith("/api/products") && !path.endsWith("/activate"))
                            || "/api/warehouses".equals(path)
                            || ("DELETE".equals(httpMethod) && "/api/warehouses/{warehouseId}".equals(path))
                            || ("PATCH".equals(httpMethod) && "/api/inventory/reconciliation/discrepancies/{id}".equals(path))
                            || path.startsWith("/api/organizations/current/members")
                    ));
            if (supportsConflict) {
                ensureErrorResponse(responses, "409", "Domain state conflict, deactivation guard, duplicate key, optimistic locking mismatch, or idempotency payload conflict");
            }
            if (hasIdempotencyHeader) {
                ensureErrorResponse(responses, "410", "Idempotency replay record expired after 7-day window; inspect resourceId before retrying");
            }
            if (RATE_LIMITED_AUTH_PATHS.contains(path)) {
                ensureErrorResponse(responses, "429", "Authentication endpoint rate limit exceeded");
            }
            if ("/api/auth/demo-login".equals(path)) {
                ensureErrorResponse(responses, "503", "Demo visitor account or provisioning is currently unavailable");
            }
            operation.setResponses(responses);

            return operation;
        };
    }

    @Bean
    public OpenApiCustomizer stockGuardErrorSchemaAndSortingCustomizer() {
        return openApi -> {
            if (openApi.getComponents() == null) {
                openApi.setComponents(new Components());
            }
            Map<String, Schema> schemas = openApi.getComponents().getSchemas();
            if (schemas == null) {
                schemas = new LinkedHashMap<>();
            }
            schemas.put("ErrorResponse", buildErrorResponseSchema());
            enforceArrayMinItems(schemas, "CreateOrderRequest", "items", 1);
            enforceArrayMinItems(schemas, "CreateTransferRequest", "items", 1);
            openApi.getComponents().setSchemas(new TreeMap<>(schemas));

            if (openApi.getPaths() != null) {
                io.swagger.v3.oas.models.Paths sortedPaths = new io.swagger.v3.oas.models.Paths();
                new TreeMap<>(openApi.getPaths()).forEach(sortedPaths::addPathItem);
                openApi.setPaths(sortedPaths);
            }
        };
    }

    private static Schema<?> buildErrorResponseSchema() {
        Schema<Object> schema = new Schema<>(SpecVersion.V31);
        schema.setTypes(new LinkedHashSet<>(List.of("object")));
        schema.setRequired(List.of("timestamp", "status", "error", "message"));
        schema.addProperty("timestamp", new StringSchema().format("date-time").example("2026-12-06T10:30:00Z"));
        schema.addProperty("status", new io.swagger.v3.oas.models.media.IntegerSchema().example(409));
        schema.addProperty("error", new StringSchema().example("Conflict"));
        schema.addProperty("code", nullableStringSchema(null, "PRODUCT_UOM_IMMUTABLE"));
        schema.addProperty("message", new StringSchema().example("Cannot change baseUom or allowFractional after product history exists."));
        schema.addProperty("path", nullableStringSchema(null, "/api/products/9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d"));
        schema.addProperty("resourceType", nullableStringSchema(null, "ORDER"));
        schema.addProperty("resourceId", nullableStringSchema("uuid", null));
        Schema<Object> detailsSchema = new Schema<>(SpecVersion.V31);
        detailsSchema.setTypes(new LinkedHashSet<>(List.of("object", "null")));
        detailsSchema.setAdditionalProperties(true);
        schema.addProperty("details", detailsSchema);
        return schema;
    }

    private static Schema<?> nullableStringSchema(String format, String example) {
        Schema<Object> schema = new Schema<>(SpecVersion.V31);
        schema.setTypes(new LinkedHashSet<>(List.of("string", "null")));
        if (format != null) {
            schema.setFormat(format);
        }
        if (example != null) {
            schema.setExample(example);
        }
        return schema;
    }

    private static void ensureErrorResponse(ApiResponses responses, String statusCode, String description) {
        if (responses.containsKey(statusCode)) {
            return;
        }
        ApiResponse apiResponse = new ApiResponse()
                .description(description)
                .content(new Content().addMediaType(
                        "application/json",
                        new MediaType().schema(new Schema<>().$ref(ERROR_SCHEMA_REF))
                ));
        responses.addApiResponse(statusCode, apiResponse);
    }

    private static void upsertHeaderParameter(Operation operation, String headerName, String ref) {
        List<Parameter> params = operation.getParameters() != null
                ? new ArrayList<>(operation.getParameters())
                : new ArrayList<>();
        params.removeIf(p -> headerName.equalsIgnoreCase(p.getName()) && ("header".equalsIgnoreCase(p.getIn()) || p.get$ref() != null));
        params.removeIf(p -> ref.equals(p.get$ref()));
        params.add(new Parameter().$ref(ref));
        operation.setParameters(params);
    }

    private static void upsertOptionalOrgHeaderOnLogout(Operation operation) {
        List<Parameter> params = operation.getParameters() != null
                ? new ArrayList<>(operation.getParameters())
                : new ArrayList<>();
        boolean exists = params.stream().anyMatch(p -> "X-Organization-Id".equalsIgnoreCase(p.getName()));
        if (!exists) {
            params.add(new Parameter()
                    .name("X-Organization-Id")
                    .in("header")
                    .required(false)
                    .description("Optional active tenant organization UUID used to record session revocation audit logs on logout.")
                    .schema(new StringSchema().format("uuid")));
            operation.setParameters(params);
        }
    }

    private static void stripPrincipalParameters(Operation operation, HandlerMethod handlerMethod) {
        if (operation.getParameters() == null) {
            return;
        }
        List<Parameter> params = new ArrayList<>(operation.getParameters());
        for (var param : handlerMethod.getMethodParameters()) {
            if (param.hasParameterAnnotation(AuthenticationPrincipal.class)) {
                String paramName = param.getParameterName();
                if (paramName != null) {
                    params.removeIf(p -> paramName.equals(p.getName()));
                }
            }
        }
        operation.setParameters(params);
    }

    private static void enforceArrayMinItems(Map<String, Schema> schemas, String schemaName, String propertyName, int minItems) {
        Schema<?> schema = schemas.get(schemaName);
        if (schema == null || schema.getProperties() == null) {
            return;
        }
        Schema<?> propSchema = schema.getProperties().get(propertyName);
        if (propSchema != null) {
            propSchema.setMinItems(minItems);
        }
    }

    private static boolean hasQuantityPlainStringSerializer(Annotation[] annotations) {
        if (annotations == null) {
            return false;
        }
        for (Annotation ann : annotations) {
            if (ann instanceof JsonSerialize jsonSerialize && jsonSerialize.using() == QuantityPlainStringSerializer.class) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasRequestHeader(Method method, String headerName) {
        for (Annotation[] paramAnns : method.getParameterAnnotations()) {
            for (Annotation ann : paramAnns) {
                if (ann instanceof RequestHeader rh) {
                    if (headerName.equals(rh.name()) || headerName.equals(rh.value())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static String resolveOperationPath(HandlerMethod handlerMethod) {
        String classPath = "";
        var classReqMapping = handlerMethod.getBeanType().getAnnotation(org.springframework.web.bind.annotation.RequestMapping.class);
        if (classReqMapping != null) {
            String[] values = classReqMapping.value().length > 0 ? classReqMapping.value() : classReqMapping.path();
            if (values.length > 0) {
                classPath = values[0];
            }
        }
        String methodPath = extractMethodMappingPath(handlerMethod.getMethod());
        if (methodPath.startsWith("/api/")) {
            return methodPath;
        }
        String combined = (classPath + methodPath).replaceAll("//+", "/");
        return combined;
    }

    private static String resolveHttpMethod(HandlerMethod handlerMethod) {
        Method method = handlerMethod.getMethod();
        if (method.isAnnotationPresent(org.springframework.web.bind.annotation.GetMapping.class)) return "GET";
        if (method.isAnnotationPresent(org.springframework.web.bind.annotation.PostMapping.class)) return "POST";
        if (method.isAnnotationPresent(org.springframework.web.bind.annotation.PutMapping.class)) return "PUT";
        if (method.isAnnotationPresent(org.springframework.web.bind.annotation.PatchMapping.class)) return "PATCH";
        if (method.isAnnotationPresent(org.springframework.web.bind.annotation.DeleteMapping.class)) return "DELETE";
        var req = method.getAnnotation(org.springframework.web.bind.annotation.RequestMapping.class);
        if (req != null && req.method().length > 0) {
            return req.method()[0].name();
        }
        return "";
    }

    private static String extractMethodMappingPath(Method method) {
        var get = method.getAnnotation(org.springframework.web.bind.annotation.GetMapping.class);
        if (get != null) return firstOrEmpty(get.value(), get.path());
        var post = method.getAnnotation(org.springframework.web.bind.annotation.PostMapping.class);
        if (post != null) return firstOrEmpty(post.value(), post.path());
        var put = method.getAnnotation(org.springframework.web.bind.annotation.PutMapping.class);
        if (put != null) return firstOrEmpty(put.value(), put.path());
        var patch = method.getAnnotation(org.springframework.web.bind.annotation.PatchMapping.class);
        if (patch != null) return firstOrEmpty(patch.value(), patch.path());
        var delete = method.getAnnotation(org.springframework.web.bind.annotation.DeleteMapping.class);
        if (delete != null) return firstOrEmpty(delete.value(), delete.path());
        var req = method.getAnnotation(org.springframework.web.bind.annotation.RequestMapping.class);
        if (req != null) return firstOrEmpty(req.value(), req.path());
        return "";
    }

    private static String firstOrEmpty(String[] primary, String[] fallback) {
        if (primary != null && primary.length > 0) return primary[0];
        if (fallback != null && fallback.length > 0) return fallback[0];
        return "";
    }
}
