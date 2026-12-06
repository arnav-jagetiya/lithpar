package com.stockguard.openapi;

import io.swagger.v3.core.util.Yaml;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springdoc.webmvc.api.OpenApiWebMvcResource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "springdoc.api-docs.enabled=true",
                "springdoc.paths-to-match=/api/**",
                "springdoc.writer-with-order-by-keys=true"
        }
)
@ActiveProfiles("dev")
class OpenApiContractTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("stockguard_test")
            .withUsername("test_user")
            .withPassword("test_pass")
            .withInitScript("init-test-roles.sql");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "stockguard_app");
        registry.add("spring.datasource.password", () -> "test_app_pass");
        registry.add("spring.flyway.url", postgres::getJdbcUrl);
        registry.add("spring.flyway.user", () -> "stockguard_owner");
        registry.add("spring.flyway.password", () -> "test_owner_pass");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("stockguard.security.bootstrap.enabled", () -> "false");
    }

    @Autowired
    private OpenApiWebMvcResource openApiWebMvcResource;

    @Autowired
    private RequestMappingHandlerMapping requestMappingHandlerMapping;

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Test
    @DisplayName("Committed docs/api/openapi.yaml matches live generated Springdoc YAML without drift")
    void committedOpenApiSpecMatchesGeneratedContract() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v3/api-docs.yaml");
        byte[] yamlBytes = openApiWebMvcResource.openapiYaml(request, "", Locale.ENGLISH);
        String generatedYaml = normalizeNewlines(new String(yamlBytes, StandardCharsets.UTF_8));

        Path specPath = resolveOpenApiSpecPath();
        if (Boolean.getBoolean("stockguard.openapi.write")) {
            Files.createDirectories(specPath.getParent());
            Files.writeString(specPath, generatedYaml, StandardCharsets.UTF_8);
        }

        assertThat(Files.exists(specPath))
                .withFailMessage("Missing OpenAPI specification at %s", specPath.toAbsolutePath())
                .isTrue();

        String committedYaml = normalizeNewlines(Files.readString(specPath, StandardCharsets.UTF_8));
        assertThat(committedYaml)
                .withFailMessage("OpenAPI contract drift detected! Regenerate docs/api/openapi.yaml via: ./mvnw test -Dtest=OpenApiContractTest -Dstockguard.openapi.write=true")
                .isEqualTo(generatedYaml);
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("OpenAPI spec covers all 12 Spring MVC controllers, hides internal routes, enforces decimal strings and headers")
    void openApiCoversAllControllerRoutesSecurityDecimalStringsAndErrors() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v3/api-docs.yaml");
        String generatedYaml = new String(
                openApiWebMvcResource.openapiYaml(request, "", Locale.ENGLISH),
                StandardCharsets.UTF_8
        );

        Map<String, Object> spec = Yaml.mapper().readValue(generatedYaml, Map.class);
        Map<String, Object> paths = (Map<String, Object>) spec.get("paths");
        assertThat(paths).isNotEmpty();

        // 1. Every live @RestController /api/** endpoint + method must exist in OpenAPI paths
        Set<String> expectedControllerOps = collectLiveControllerOperations();
        Set<String> openApiOps = collectOpenApiOperations(paths);

        assertThat(expectedControllerOps).isNotEmpty();
        assertThat(openApiOps).containsAll(expectedControllerOps);
        assertThat(expectedControllerOps).containsAll(openApiOps);

        // 2. Internal actuator or swagger endpoints must never appear in business API spec
        assertThat(paths.keySet()).noneMatch(p -> p.startsWith("/actuator") || p.startsWith("/v3/api-docs"));

        // 3. Even when Springdoc bean exists in test, SecurityConfig denies HTTP /v3/api-docs requests
        MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();
        mockMvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/v3/api-docs.yaml").with(user("openapi-probe"))).andExpect(status().isForbidden());

        // 4. Verify decimal-string serialization schemas, UOM history flag, ErrorResponse & idempotency headers
        Map<String, Object> components = (Map<String, Object>) spec.get("components");
        Map<String, Object> schemas = (Map<String, Object>) components.get("schemas");

        assertThat(schemas).containsKeys(
                "ErrorResponse",
                "ProductResponse",
                "InventoryBalanceResponse",
                "OrderDetailResponse",
                "OrderItemResponse",
                "TransferResponse",
                "ReservationResponse",
                "ReconciliationReportResponse",
                "DiscrepancyPageResponse",
                "DashboardSummaryResponse",
                "OrganizationSettingsResponse",
                "AuditLogPageResponse"
        );

        assertSchemaPropertyType(schemas, "InventoryBalanceResponse", "onHand", "string");
        assertSchemaPropertyType(schemas, "InventoryBalanceResponse", "reserved", "string");
        assertSchemaPropertyType(schemas, "InventoryBalanceResponse", "available", "string");
        assertSchemaPropertyType(schemas, "OrderItemResponse", "quantity", "string");
        assertSchemaPropertyType(schemas, "OrderItemResponse", "unitPrice", "number");
        assertSchemaPropertyType(schemas, "ProductResponse", "reorderThreshold", "string");
        assertSchemaPropertyType(schemas, "ProductResponse", "hasUsageHistory", "boolean");

        // 5. Verify PATCH (not PUT) on /api/organizations/current/settings and required headers on /api/transfers
        Map<String, Object> orgSettingsOps = (Map<String, Object>) paths.get("/api/organizations/current/settings");
        assertThat(orgSettingsOps).containsKeys("get", "patch").doesNotContainKey("put");

        Map<String, Object> transferPost = (Map<String, Object>) ((Map<String, Object>) paths.get("/api/transfers")).get("post");
        List<Map<String, Object>> transferParams = (List<Map<String, Object>>) transferPost.get("parameters");
        assertThat(transferParams).extracting(p -> (String) p.get("$ref"))
                .contains("#/components/parameters/OrganizationHeader", "#/components/parameters/IdempotencyKeyHeader");
        Map<String, Object> transferResponses = (Map<String, Object>) transferPost.get("responses");
        assertThat(transferResponses).containsKeys("201", "400", "401", "403", "404", "409", "410");

        // 6. Verify reservation creation HTTP 200 status & entity POST 404s & demo-login 503 & GETs without spurious 409
        Map<String, Object> reservationPostResponses = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) paths.get("/api/reservations")).get("post")).get("responses");
        assertThat(reservationPostResponses).containsKeys("200", "404", "409", "410").doesNotContainKey("201");
        Map<String, Object> orderReserveResponses = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) paths.get("/api/orders/{orderId}/reserve")).get("post")).get("responses");
        assertThat(orderReserveResponses).containsKeys("200", "404", "409", "410").doesNotContainKey("201");
        Map<String, Object> demoLoginResponses = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) paths.get("/api/auth/demo-login")).get("post")).get("responses");
        assertThat(demoLoginResponses).containsKeys("200", "400", "403", "429", "503");

        for (String getWithoutConflictPath : List.of(
                "/api/products",
                "/api/products/{productId}",
                "/api/warehouses",
                "/api/warehouses/{warehouseId}",
                "/api/dashboard/warehouses/{id}",
                "/api/inventory/reconciliation/discrepancies",
                "/api/inventory/reconciliation/discrepancies/{id}",
                "/api/organizations/current/memberships"
        )) {
            Map<String, Object> getResponses = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) paths.get(getWithoutConflictPath)).get("get")).get("responses");
            assertThat(getResponses).withFailMessage("Unexpected 409 on GET %s", getWithoutConflictPath).doesNotContainKey("409");
        }

        // 7. Verify IdempotencyKeyHeader, Array minItems/maxItems, and OpenAPI 3.1 ErrorResponse types/nullability
        Map<String, Object> parameters = (Map<String, Object>) components.get("parameters");
        Map<String, Object> idempHeader = (Map<String, Object>) parameters.get("IdempotencyKeyHeader");
        Map<String, Object> idempSchema = (Map<String, Object>) idempHeader.get("schema");
        assertThat(idempSchema).containsEntry("minLength", 16).containsEntry("maxLength", 128).doesNotContainKey("format");

        assertArrayBounds(schemas, "CreateOrderRequest", "items", 1, 100);
        assertArrayBounds(schemas, "CreateTransferRequest", "items", 1, 100);

        Map<String, Object> errorProps = (Map<String, Object>) ((Map<String, Object>) schemas.get("ErrorResponse")).get("properties");
        assertThat((List<String>) ((Map<String, Object>) errorProps.get("details")).get("type")).containsExactlyInAnyOrder("object", "null");
        for (String nullableField : List.of("code", "path", "resourceId", "resourceType")) {
            assertThat((List<String>) ((Map<String, Object>) errorProps.get(nullableField)).get("type")).containsExactlyInAnyOrder("string", "null");
        }
    }

    @SuppressWarnings("unchecked")
    private void assertArrayBounds(Map<String, Object> schemas, String schemaName, String field, int minItems, int maxItems) {
        Map<String, Object> props = (Map<String, Object>) ((Map<String, Object>) schemas.get(schemaName)).get("properties");
        Map<String, Object> prop = (Map<String, Object>) props.get(field);
        assertThat(prop).containsEntry("minItems", minItems).containsEntry("maxItems", maxItems);
    }

    private Set<String> collectLiveControllerOperations() {
        Set<String> ops = new TreeSet<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : requestMappingHandlerMapping.getHandlerMethods().entrySet()) {
            HandlerMethod hm = entry.getValue();
            if (!hm.getBeanType().getPackageName().startsWith("com.stockguard")) {
                continue;
            }
            Set<String> patterns = entry.getKey().getPatternValues();
            Set<RequestMethod> methods = entry.getKey().getMethodsCondition().getMethods();
            for (String pattern : patterns) {
                if (!pattern.startsWith("/api/")) {
                    continue;
                }
                for (RequestMethod method : methods) {
                    ops.add(method.name() + " " + pattern);
                }
            }
        }
        return ops;
    }

    @SuppressWarnings("unchecked")
    private Set<String> collectOpenApiOperations(Map<String, Object> paths) {
        Set<String> ops = new TreeSet<>();
        for (Map.Entry<String, Object> pathEntry : paths.entrySet()) {
            String path = pathEntry.getKey();
            Map<String, Object> methods = (Map<String, Object>) pathEntry.getValue();
            for (String method : methods.keySet()) {
                if (Set.of("get", "post", "put", "patch", "delete").contains(method.toLowerCase(Locale.ROOT))) {
                    ops.add(method.toUpperCase(Locale.ROOT) + " " + path);
                }
            }
        }
        return ops;
    }

    @SuppressWarnings("unchecked")
    private void assertSchemaPropertyType(Map<String, Object> schemas, String schemaName, String field, String expectedType) {
        Map<String, Object> schema = (Map<String, Object>) schemas.get(schemaName);
        Map<String, Object> props = (Map<String, Object>) schema.get("properties");
        Map<String, Object> prop = (Map<String, Object>) props.get(field);
        assertThat(prop)
                .withFailMessage("Missing property %s.%s in OpenAPI schema", schemaName, field)
                .isNotNull();
        assertThat(prop.get("type"))
                .withFailMessage("Expected %s.%s type=%s but was %s", schemaName, field, expectedType, prop.get("type"))
                .isEqualTo(expectedType);
    }

    private static Path resolveOpenApiSpecPath() {
        Path fromBackendDir = Path.of("..", "docs", "api", "openapi.yaml");
        if (Files.exists(fromBackendDir.getParent())) {
            return fromBackendDir.normalize();
        }
        return Path.of("docs", "api", "openapi.yaml").normalize();
    }

    private static String normalizeNewlines(String input) {
        return input.replace("\r\n", "\n").stripTrailing() + "\n";
    }
}
