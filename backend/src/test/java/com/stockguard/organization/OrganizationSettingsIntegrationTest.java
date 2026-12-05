package com.stockguard.organization;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stockguard.audit.domain.AuditAction;
import com.stockguard.organization.domain.Organization;
import com.stockguard.organization.domain.OrganizationMembership;
import com.stockguard.organization.domain.Role;
import com.stockguard.organization.repository.OrganizationMembershipRepository;
import com.stockguard.organization.repository.OrganizationRepository;
import com.stockguard.security.domain.AuthSession;
import com.stockguard.security.domain.User;
import com.stockguard.security.repository.AuthSessionRepository;
import com.stockguard.security.repository.UserRepository;
import com.stockguard.security.service.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("dev")
class OrganizationSettingsIntegrationTest {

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
    private WebApplicationContext wac;

    @Autowired
    private OrganizationRepository organizationRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OrganizationMembershipRepository membershipRepository;

    @Autowired
    private AuthSessionRepository authSessionRepository;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private MockMvc mockMvc;
    private UUID orgAId;
    private UUID orgBId;
    private String adminJwt;
    private String managerJwt;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(wac)
                .apply(springSecurity())
                .build();

        Organization orgA = organizationRepository.save(Organization.create("Settings Org A " + UUID.randomUUID()));
        Organization orgB = organizationRepository.save(Organization.create("Settings Org B " + UUID.randomUUID()));
        orgAId = orgA.getId();
        orgBId = orgB.getId();

        User adminUser = userRepository.save(User.create("settings.admin." + UUID.randomUUID() + "@stockguard.io", "hash"));
        User managerUser = userRepository.save(User.create("settings.mgr." + UUID.randomUUID() + "@stockguard.io", "hash"));

        membershipRepository.save(OrganizationMembership.create(orgAId, adminUser.getId(), Role.ADMIN));
        membershipRepository.save(OrganizationMembership.create(orgAId, managerUser.getId(), Role.MANAGER));

        Instant exp = Instant.now().plus(7, ChronoUnit.DAYS);
        AuthSession adminSession = authSessionRepository.save(AuthSession.create(adminUser.getId(), exp, "127.0.0.1", "JUnit"));
        AuthSession managerSession = authSessionRepository.save(AuthSession.create(managerUser.getId(), exp, "127.0.0.1", "JUnit"));

        adminJwt = jwtService.generateAccessToken(adminUser.getId(), adminUser.getNormalizedEmail(), adminSession.getId());
        managerJwt = jwtService.generateAccessToken(managerUser.getId(), managerUser.getNormalizedEmail(), managerSession.getId());
    }

    @Test
    @DisplayName("ADMIN updates currency and timezone, emits audit log, and auth /me + /switch-org reflect changes immediately")
    void adminUpdatesSettingsAndReflectedInAuthContext() throws Exception {
        mockMvc.perform(get("/api/organizations/current/settings")
                        .header("Authorization", "Bearer " + managerJwt)
                        .header("X-Organization-Id", orgAId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultCurrency").value("INR"))
                .andExpect(jsonPath("$.timezone").value("Asia/Kolkata"));

        String patchBody = objectMapper.writeValueAsString(Map.of(
                "defaultCurrency", "usd",
                "timezone", "America/New_York"
        ));

        mockMvc.perform(patch("/api/organizations/current/settings")
                        .header("Authorization", "Bearer " + adminJwt)
                        .header("X-Organization-Id", orgAId.toString())
                        .header("X-StockGuard-CSRF", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(patchBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultCurrency").value("USD"))
                .andExpect(jsonPath("$.timezone").value("America/New_York"));

        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE organization_id = ? AND action = ?",
                Integer.class, orgAId, AuditAction.ORGANIZATION_SETTINGS_UPDATED
        );
        assertThat(auditCount).isEqualTo(1);

        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + adminJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberships[0].defaultCurrency").value("USD"))
                .andExpect(jsonPath("$.memberships[0].timezone").value("America/New_York"));

        mockMvc.perform(post("/api/auth/switch-org")
                        .header("Authorization", "Bearer " + adminJwt)
                        .header("X-StockGuard-CSRF", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetOrganizationId", orgAId.toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultCurrency").value("USD"))
                .andExpect(jsonPath("$.timezone").value("America/New_York"));
    }

    @Test
    @DisplayName("Rejects invalid currency/timezone (400), non-ADMIN role (403), and cross-org settings access (403)")
    void enforcesValidationRbacAndTenantIsolation() throws Exception {
        mockMvc.perform(patch("/api/organizations/current/settings")
                        .header("Authorization", "Bearer " + managerJwt)
                        .header("X-Organization-Id", orgAId.toString())
                        .header("X-StockGuard-CSRF", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"defaultCurrency\":\"EUR\",\"timezone\":\"UTC\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(patch("/api/organizations/current/settings")
                        .header("Authorization", "Bearer " + adminJwt)
                        .header("X-Organization-Id", orgBId.toString())
                        .header("X-StockGuard-CSRF", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"defaultCurrency\":\"EUR\",\"timezone\":\"UTC\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(patch("/api/organizations/current/settings")
                        .header("Authorization", "Bearer " + adminJwt)
                        .header("X-Organization-Id", orgAId.toString())
                        .header("X-StockGuard-CSRF", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"defaultCurrency\":\"ZZZ\",\"timezone\":\"UTC\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(patch("/api/organizations/current/settings")
                        .header("Authorization", "Bearer " + adminJwt)
                        .header("X-Organization-Id", orgAId.toString())
                        .header("X-StockGuard-CSRF", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"defaultCurrency\":\"EUR\",\"timezone\":\"Mars/Olympus_Mons\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(put("/api/organizations/current/settings")
                        .header("Authorization", "Bearer " + adminJwt)
                        .header("X-Organization-Id", orgAId.toString())
                        .header("X-StockGuard-CSRF", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"defaultCurrency\":\"EUR\",\"timezone\":\"UTC\"}"))
                .andExpect(status().isMethodNotAllowed());
    }
}
