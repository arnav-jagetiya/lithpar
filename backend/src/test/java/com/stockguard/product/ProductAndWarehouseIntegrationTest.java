package com.stockguard.product;

import com.stockguard.audit.domain.AuditAction;
import com.stockguard.audit.domain.AuditEntityType;
import com.stockguard.audit.domain.AuditLog;
import com.stockguard.audit.service.AuditLogService;
import com.stockguard.inventory.dto.AdjustStockRequest;
import com.stockguard.inventory.dto.ReceiveStockRequest;
import com.stockguard.inventory.service.InventoryService;
import com.stockguard.organization.domain.Organization;
import com.stockguard.organization.domain.OrganizationMembership;
import com.stockguard.organization.domain.Role;
import com.stockguard.organization.repository.OrganizationMembershipRepository;
import com.stockguard.organization.repository.OrganizationRepository;
import com.stockguard.product.domain.Product;
import com.stockguard.product.dto.CreateProductRequest;
import com.stockguard.product.dto.ProductResponse;
import com.stockguard.product.dto.UpdateProductRequest;
import com.stockguard.product.service.ProductService;
import com.stockguard.security.domain.AuthSession;
import com.stockguard.security.domain.User;
import com.stockguard.security.repository.AuthSessionRepository;
import com.stockguard.security.repository.UserRepository;
import com.stockguard.security.service.JwtService;
import com.stockguard.shared.exception.DuplicateResourceException;
import com.stockguard.shared.exception.InvalidOperationException;
import com.stockguard.shared.exception.ResourceConflictException;
import com.stockguard.testutil.TestIdempotency;
import com.stockguard.warehouse.dto.CreateWarehouseRequest;
import com.stockguard.warehouse.dto.WarehouseResponse;
import com.stockguard.warehouse.service.WarehouseService;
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

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("dev")
class ProductAndWarehouseIntegrationTest {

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
    private OrganizationRepository organizationRepository;

    @Autowired
    private OrganizationMembershipRepository membershipRepository;

    @Autowired
    private ProductService productService;

    @Autowired
    private WarehouseService warehouseService;

    @Autowired
    private InventoryService inventoryService;

    @Autowired
    private AuditLogService auditLogService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private WebApplicationContext wac;

    @Autowired
    private AuthSessionRepository authSessionRepository;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private MockMvc mockMvc;
    private UUID orgAId;
    private UUID orgBId;
    private UUID actorUserId;
    private String actorJwt;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(wac)
                .apply(springSecurity())
                .build();
        Organization orgA = organizationRepository.save(Organization.create("Organization A " + UUID.randomUUID()));
        Organization orgB = organizationRepository.save(Organization.create("Organization B " + UUID.randomUUID()));
        orgAId = orgA.getId();
        orgBId = orgB.getId();
        User actorUser = userRepository.save(User.create("cat." + UUID.randomUUID() + "@stockguard.com", "hash"));
        actorUserId = actorUser.getId();
        membershipRepository.save(OrganizationMembership.create(orgAId, actorUserId, Role.ADMIN));
        AuthSession session = authSessionRepository.save(
                AuthSession.create(actorUserId, Instant.now().plus(7, ChronoUnit.DAYS), "127.0.0.1", "JUnit")
        );
        actorJwt = jwtService.generateAccessToken(actorUserId, actorUser.getNormalizedEmail(), session.getId());
    }

    @Test
    @DisplayName("Product SKU is unique within an organization but independent across organizations")
    void productSkuUniquePerOrgIndependentAcrossOrgs() {
        CreateProductRequest reqA = new CreateProductRequest("item-alpha", "Item Alpha Org A", "Org A item");
        ProductResponse prodA = productService.createProduct(orgAId, reqA);
        assertThat(prodA.normalizedSku()).isEqualTo("ITEM-ALPHA");

        // Attempt duplicate in Org A must fail
        CreateProductRequest dupReq = new CreateProductRequest("  ITEM-ALPHA  ", "Duplicate Item", null);
        assertThatThrownBy(() -> productService.createProduct(orgAId, dupReq))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("already exists in organization");

        // Same SKU in Org B MUST succeed (cross-tenant independence)
        CreateProductRequest reqB = new CreateProductRequest("ITEM-ALPHA", "Item Alpha Org B", "Org B item");
        ProductResponse prodB = productService.createProduct(orgBId, reqB);
        assertThat(prodB.normalizedSku()).isEqualTo("ITEM-ALPHA");
        assertThat(prodB.organizationId()).isEqualTo(orgBId);
    }

    @Test
    @DisplayName("Warehouse code is unique within an organization but independent across organizations")
    void warehouseCodeUniquePerOrgIndependentAcrossOrgs() {
        CreateWarehouseRequest whA = new CreateWarehouseRequest("wh-east-01", "East WH Org A", "New York", 1);
        WarehouseResponse respA = warehouseService.createWarehouse(orgAId, whA);
        assertThat(respA.normalizedCode()).isEqualTo("WH-EAST-01");

        // Duplicate in Org A must fail
        CreateWarehouseRequest dupWh = new CreateWarehouseRequest("  WH-EAST-01 ", "Duplicate East WH", "Boston", 2);
        assertThatThrownBy(() -> warehouseService.createWarehouse(orgAId, dupWh))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("already exists in organization");

        // Same code in Org B MUST succeed
        CreateWarehouseRequest whB = new CreateWarehouseRequest("WH-EAST-01", "East WH Org B", "Newark", 1);
        WarehouseResponse respB = warehouseService.createWarehouse(orgBId, whB);
        assertThat(respB.normalizedCode()).isEqualTo("WH-EAST-01");
        assertThat(respB.organizationId()).isEqualTo(orgBId);
    }

    @Test
    @DisplayName("Product search and soft deactivation in live PostgreSQL")
    void productSearchAndSoftDeactivation() {
        ProductResponse p1 = productService.createProduct(orgAId, new CreateProductRequest("LAPTOP-PRO", "Pro Laptop", null));
        ProductResponse p2 = productService.createProduct(orgAId, new CreateProductRequest("PHONE-MAX", "Max Phone", null));

        List<ProductResponse> allActive = productService.listProducts(orgAId, null, true);
        assertThat(allActive).extracting(ProductResponse::normalizedSku).contains("LAPTOP-PRO", "PHONE-MAX");

        // Soft deactivation
        productService.deactivateProduct(orgAId, p1.id());

        List<ProductResponse> activeAfterDeactivation = productService.listProducts(orgAId, null, true);
        assertThat(activeAfterDeactivation).extracting(ProductResponse::normalizedSku).doesNotContain("LAPTOP-PRO");
        assertThat(activeAfterDeactivation).extracting(ProductResponse::normalizedSku).contains("PHONE-MAX");

        List<ProductResponse> allIncludingInactive = productService.listProducts(orgAId, null, false);
        assertThat(allIncludingInactive).extracting(ProductResponse::normalizedSku).contains("LAPTOP-PRO", "PHONE-MAX");

        ProductResponse reactivated = productService.activateProduct(orgAId, actorUserId, p1.id());
        assertThat(reactivated.active()).isTrue();
    }

    @Test
    @DisplayName("Product UOM/allowFractional immutability, deactivation guards (stock & PENDING orders), and audit lifecycle in PostgreSQL")
    void productUomImmutabilityDeactivationGuardsAndAudit() {
        ProductResponse prod = productService.createProduct(orgAId, actorUserId, new CreateProductRequest(
                "SKU-CHEM-01", "Solvent", "Industrial solvent", "L", true, new BigDecimal("10.5")
        ));
        WarehouseResponse wh = warehouseService.createWarehouse(orgAId, actorUserId,
                new CreateWarehouseRequest("WH-CHEM", "Chemical WH", "Bay 2", 1));

        // Pre-history UOM change succeeds
        ProductResponse updatedPreHistory = productService.updateProduct(orgAId, actorUserId, prod.id(),
                new UpdateProductRequest("Solvent A", "Refined", "ML", true, new BigDecimal("500.25")));
        assertThat(updatedPreHistory.baseUom()).isEqualTo("ML");

        // Receive stock -> creates history and active balance
        inventoryService.receiveStock(orgAId, actorUserId,
                new ReceiveStockRequest(prod.id(), wh.id(), new BigDecimal("5.25"), null, "Initial receipt"),
                TestIdempotency.nextKey());

        // UOM/allowFractional change blocked with 409 PRODUCT_UOM_IMMUTABLE after history exists
        assertThatThrownBy(() -> productService.updateProduct(orgAId, actorUserId, prod.id(),
                new UpdateProductRequest("Solvent A", "Refined", "L", false, new BigDecimal("500"))))
                .isInstanceOf(ResourceConflictException.class)
                .satisfies(ex -> assertThat(((ResourceConflictException) ex).getCode()).isEqualTo("PRODUCT_UOM_IMMUTABLE"));

        // Deactivate product blocked with 409 PRODUCT_HAS_ACTIVE_STOCK while on_hand > 0
        assertThatThrownBy(() -> productService.deactivateProduct(orgAId, actorUserId, prod.id()))
                .isInstanceOf(ResourceConflictException.class)
                .satisfies(ex -> assertThat(((ResourceConflictException) ex).getCode()).isEqualTo("PRODUCT_HAS_ACTIVE_STOCK"));

        // Warehouse deactivation also blocked with 409 WAREHOUSE_HAS_ACTIVE_STOCK
        assertThatThrownBy(() -> warehouseService.deactivateWarehouse(orgAId, actorUserId, wh.id()))
                .isInstanceOf(ResourceConflictException.class)
                .satisfies(ex -> {
                    ResourceConflictException conflict = (ResourceConflictException) ex;
                    assertThat(conflict.getCode()).isEqualTo("WAREHOUSE_HAS_ACTIVE_STOCK");
                    assertThat(conflict.getDetails()).containsEntry("affectedSkuCount", 1);
                });

        // Deplete stock to 0 -> warehouse can now be deactivated and reactivated
        inventoryService.adjustStock(orgAId, actorUserId,
                new AdjustStockRequest(prod.id(), wh.id(), new BigDecimal("-5.25"), "Consumed in QC", null),
                TestIdempotency.nextKey());
        assertThat(warehouseService.deactivateWarehouse(orgAId, actorUserId, wh.id()).active()).isFalse();
        assertThat(warehouseService.activateWarehouse(orgAId, actorUserId, wh.id()).active()).isTrue();

        // Insert PENDING order -> blocks product deactivation with blockingOrderIds
        UUID pendingOrderId = UUID.randomUUID();
        String orderNum = "ORD-" + UUID.randomUUID().toString().substring(0, 8);
        jdbcTemplate.update("""
                INSERT INTO orders (id, organization_id, order_number, status, external_order_reference, currency, total_amount, actor_user_id, created_at, updated_at)
                VALUES (?, ?, ?, 'PENDING', ?, 'USD', 100.0000, ?, NOW(), NOW())
                """, pendingOrderId, orgAId, orderNum, orderNum, actorUserId);
        jdbcTemplate.update("""
                INSERT INTO order_items (id, organization_id, order_id, line_number, product_id, sku_snapshot, name_snapshot, quantity, uom_snapshot, unit_price, created_at)
                VALUES (gen_random_uuid(), ?, ?, 1, ?, 'SKU-CHEM-01', 'Solvent A', 2, 'ML', 50.0000, NOW())
                """, orgAId, pendingOrderId, prod.id());

        assertThatThrownBy(() -> productService.deactivateProduct(orgAId, actorUserId, prod.id()))
                .isInstanceOf(ResourceConflictException.class)
                .satisfies(ex -> {
                    ResourceConflictException conflict = (ResourceConflictException) ex;
                    assertThat(conflict.getCode()).isEqualTo("PRODUCT_HAS_PENDING_ORDERS");
                    assertThat(conflict.getDetails().get("blockingOrderIds").toString()).contains(pendingOrderId.toString());
                });

        // Terminal order status (CANCELLED) unblocks deactivation
        jdbcTemplate.update("UPDATE orders SET status = 'CANCELLED' WHERE id = ?", pendingOrderId);
        assertThat(productService.deactivateProduct(orgAId, actorUserId, prod.id()).active()).isFalse();
        assertThat(productService.activateProduct(orgAId, actorUserId, prod.id()).active()).isTrue();

        List<AuditLog> productLogs = auditLogService.findAuditLogs(
                orgAId, AuditEntityType.PRODUCT, null, null, null, null, 20, 0);
        assertThat(productLogs).extracting(AuditLog::getAction)
                .contains(AuditAction.PRODUCT_CREATED, AuditAction.PRODUCT_UPDATED,
                        AuditAction.PRODUCT_DEACTIVATED, AuditAction.PRODUCT_ACTIVATED);

        List<AuditLog> whLogs = auditLogService.findAuditLogs(
                orgAId, AuditEntityType.WAREHOUSE, null, null, null, null, 20, 0);
        assertThat(whLogs).extracting(AuditLog::getAction)
                .contains(AuditAction.WAREHOUSE_CREATED, AuditAction.WAREHOUSE_DEACTIVATED, AuditAction.WAREHOUSE_ACTIVATED);
    }

    @Test
    @DisplayName("Concurrent stock receipt and warehouse deactivation serialize cleanly under DB locks")
    void concurrentReceiptAndWarehouseDeactivationSerialize() throws Exception {
        ProductResponse prod = productService.createProduct(orgAId, actorUserId,
                new CreateProductRequest("SKU-RACE-1", "Race Item", null));
        WarehouseResponse wh = warehouseService.createWarehouse(orgAId, actorUserId,
                new CreateWarehouseRequest("WH-RACE-1", "Race WH", "Bay 1", 1));

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        AtomicInteger receiptSucceeded = new AtomicInteger(0);
        AtomicInteger deactivateSucceeded = new AtomicInteger(0);
        List<Throwable> unexpected = new CopyOnWriteArrayList<>();

        executor.submit(() -> {
            ready.countDown();
            try {
                start.await();
                inventoryService.receiveStock(orgAId, actorUserId,
                        new ReceiveStockRequest(prod.id(), wh.id(), 10L, null, "Race receipt"),
                        TestIdempotency.nextKey());
                receiptSucceeded.incrementAndGet();
            } catch (InvalidOperationException expectedInactive) {
                if (!expectedInactive.getMessage().contains("Warehouse is inactive")) {
                    unexpected.add(expectedInactive);
                }
            } catch (Throwable t) {
                unexpected.add(t);
            } finally {
                done.countDown();
            }
        });

        executor.submit(() -> {
            ready.countDown();
            try {
                start.await();
                warehouseService.deactivateWarehouse(orgAId, actorUserId, wh.id());
                deactivateSucceeded.incrementAndGet();
            } catch (ResourceConflictException expectedStockConflict) {
                if (!"WAREHOUSE_HAS_ACTIVE_STOCK".equals(expectedStockConflict.getCode())) {
                    unexpected.add(expectedStockConflict);
                }
            } catch (Throwable t) {
                unexpected.add(t);
            } finally {
                done.countDown();
            }
        });

        ready.await(5, TimeUnit.SECONDS);
        start.countDown();
        assertThat(done.await(15, TimeUnit.SECONDS)).isTrue();
        executor.shutdown();

        assertThat(unexpected).isEmpty();
        assertThat(receiptSucceeded.get() + deactivateSucceeded.get()).isEqualTo(1);
        boolean whActive = warehouseService.getWarehouse(orgAId, wh.id()).active();
        BigDecimal onHand = inventoryService.getBalances(orgAId, prod.id(), wh.id()).stream()
                .map(b -> b.onHand()).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (receiptSucceeded.get() == 1) {
            assertThat(whActive).isTrue();
            assertThat(onHand).isEqualByComparingTo("10");
        } else {
            assertThat(whActive).isFalse();
            assertThat(onHand).isEqualByComparingTo("0");
        }
    }

    @Test
    @DisplayName("M7 HTTP API contract: /api/products exposes hasUsageHistory consistently, rejects invalid UOM EA (400), and enforces 409 PRODUCT_UOM_IMMUTABLE")
    void productApiContractExposesUsageHistoryAndEnforcesUomRules() throws Exception {
        // Invalid UOM 'EA' rejected with 400 Bad Request
        mockMvc.perform(post("/api/products")
                        .header("Authorization", "Bearer " + actorJwt)
                        .header("X-Organization-Id", orgAId.toString())
                        .header("X-StockGuard-CSRF", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"SKU-BAD-EA\",\"name\":\"Bad EA\",\"baseUom\":\"EA\",\"allowFractional\":false}"))
                .andExpect(status().isBadRequest());

        ProductResponse usedProd = productService.createProduct(orgAId, actorUserId,
                new CreateProductRequest("SKU-USED-HTTP", "Used HTTP", null, "KG", true, new BigDecimal("5")));
        ProductResponse unusedProd = productService.createProduct(orgAId, actorUserId,
                new CreateProductRequest("SKU-NEW-HTTP", "Unused HTTP", null, "UNIT", false, BigDecimal.ZERO));
        WarehouseResponse wh = warehouseService.createWarehouse(orgAId, actorUserId,
                new CreateWarehouseRequest("WH-HTTP-1", "HTTP WH", "Bay 1", 1));

        // Before inventory movement: both have hasUsageHistory=false
        mockMvc.perform(get("/api/products/" + usedProd.id())
                        .header("Authorization", "Bearer " + actorJwt)
                        .header("X-Organization-Id", orgAId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasUsageHistory").value(false));

        // Create inventory history for usedProd
        inventoryService.receiveStock(orgAId, actorUserId,
                new ReceiveStockRequest(usedProd.id(), wh.id(), new BigDecimal("7.5"), null, "Seed"),
                TestIdempotency.nextKey());

        // Detail endpoint matches used=true
        mockMvc.perform(get("/api/products/" + usedProd.id())
                        .header("Authorization", "Bearer " + actorJwt)
                        .header("X-Organization-Id", orgAId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasUsageHistory").value(true));

        // Listing endpoint batch-resolves used=true and unused=false accurately
        mockMvc.perform(get("/api/products")
                        .header("Authorization", "Bearer " + actorJwt)
                        .header("X-Organization-Id", orgAId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id=='" + usedProd.id() + "')].hasUsageHistory").value(hasItem(true)))
                .andExpect(jsonPath("$[?(@.id=='" + unusedProd.id() + "')].hasUsageHistory").value(hasItem(false)));

        // Defense-in-depth: PUT attempting UOM change on used SKU returns 409 PRODUCT_UOM_IMMUTABLE
        mockMvc.perform(put("/api/products/" + usedProd.id())
                        .header("Authorization", "Bearer " + actorJwt)
                        .header("X-Organization-Id", orgAId.toString())
                        .header("X-StockGuard-CSRF", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Used HTTP\",\"baseUom\":\"UNIT\",\"allowFractional\":false,\"reorderThreshold\":\"5\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PRODUCT_UOM_IMMUTABLE"));
    }
}
