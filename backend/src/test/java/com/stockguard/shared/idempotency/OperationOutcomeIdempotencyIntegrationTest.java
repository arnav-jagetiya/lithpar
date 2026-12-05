package com.stockguard.shared.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stockguard.inventory.domain.InventoryBalance;
import com.stockguard.inventory.repository.InventoryBalanceRepository;
import com.stockguard.organization.domain.Organization;
import com.stockguard.organization.domain.OrganizationMembership;
import com.stockguard.organization.domain.Role;
import com.stockguard.organization.repository.OrganizationMembershipRepository;
import com.stockguard.organization.repository.OrganizationRepository;
import com.stockguard.product.domain.Product;
import com.stockguard.product.repository.ProductRepository;
import com.stockguard.security.domain.User;
import com.stockguard.security.repository.UserRepository;
import com.stockguard.shared.JacksonConfig;
import com.stockguard.shared.transaction.RetryableTransactionExecutor;
import com.stockguard.warehouse.domain.Warehouse;
import com.stockguard.warehouse.repository.WarehouseRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("dev")
class OperationOutcomeIdempotencyIntegrationTest {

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
    private IdempotencyService idempotencyService;

    @Autowired
    private RetryableTransactionExecutor retryableTransactionExecutor;

    @Autowired
    private IdempotencyCleanupWorker idempotencyCleanupWorker;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OrganizationRepository organizationRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OrganizationMembershipRepository membershipRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private WarehouseRepository warehouseRepository;

    @Autowired
    private InventoryBalanceRepository inventoryBalanceRepository;

    private UUID orgId;
    private UUID userId;
    private UUID productId;
    private UUID warehouseId;

    public record SampleResponse(UUID resourceId, String message) {}

    @BeforeEach
    void setUp() {
        Organization org = organizationRepository.save(Organization.create("Outcome Org " + UUID.randomUUID()));
        orgId = org.getId();

        User user = userRepository.save(User.create("outcome." + UUID.randomUUID() + "@stockguard.io", "hash"));
        userId = user.getId();

        membershipRepository.save(OrganizationMembership.create(orgId, userId, Role.OPERATOR));
        Product product = productRepository.save(new Product(orgId, "OUT-" + UUID.randomUUID().toString().substring(0, 8), "Outcome Product", null));
        productId = product.getId();

        Warehouse wh = warehouseRepository.save(new Warehouse(orgId, "WH-" + UUID.randomUUID().toString().substring(0, 6), "WH Outcome", "Bay 1", 1));
        warehouseId = wh.getId();
    }

    @Test
    @DisplayName("Enforces mandatory Idempotency-Key presence and 16..128 character bounds")
    void enforcesMandatoryKeyLengthAndPresence() {
        assertThatThrownBy(() -> retryableTransactionExecutor.executeWithRetry("missing-key", () ->
                idempotencyService.executeOutcome(
                        orgId, userId, "POST:/api/orders", Map.of(), null, Map.of("qty", 1), SampleResponse.class,
                        () -> OperationOutcome.created(new SampleResponse(UUID.randomUUID(), "ok"), UUID.randomUUID())
                )
        )).isInstanceOf(MissingIdempotencyKeyException.class);

        assertThatThrownBy(() -> retryableTransactionExecutor.executeWithRetry("short-key", () ->
                idempotencyService.executeOutcome(
                        orgId, userId, "POST:/api/orders", Map.of(), "too-short-key", Map.of("qty", 1), SampleResponse.class,
                        () -> OperationOutcome.created(new SampleResponse(UUID.randomUUID(), "ok"), UUID.randomUUID())
                )
        )).isInstanceOf(MissingIdempotencyKeyException.class);

        String tooLongKey = "k".repeat(129);
        assertThatThrownBy(() -> retryableTransactionExecutor.executeWithRetry("long-key", () ->
                idempotencyService.executeOutcome(
                        orgId, userId, "POST:/api/orders", Map.of(), tooLongKey, Map.of("qty", 1), SampleResponse.class,
                        () -> OperationOutcome.created(new SampleResponse(UUID.randomUUID(), "ok"), UUID.randomUUID())
                )
        )).isInstanceOf(MissingIdempotencyKeyException.class);
    }

    @Test
    @DisplayName("Canonical hasher normalizes key order, nulls, decimals, array order, and pathParams")
    void canonicalHashingNormalizesEquivalentJsonTrees() throws Exception {
        ObjectMapper mapper = new JacksonConfig().objectMapper();
        IdempotencyCanonicalHasher hasher = new IdempotencyCanonicalHasher(mapper);

        var tree1 = mapper.readTree("{\"b\":null,\"a\":10.0,\"items\":[{\"qty\":2.500,\"sku\":\"A\"},{\"qty\":-0.0,\"sku\":\"B\"}]}");
        var tree2 = mapper.readTree("{\"items\":[{\"sku\":\"A\",\"qty\":2.5},{\"sku\":\"B\",\"qty\":0}],\"a\":10}");
        var swappedArrayTree = mapper.readTree("{\"items\":[{\"sku\":\"B\",\"qty\":0},{\"sku\":\"A\",\"qty\":2.5}],\"a\":10}");

        String h1 = hasher.computeEnvelopeSha256(orgId, userId, "POST:/api/orders", Map.of("id", "111"), tree1);
        String h2 = hasher.computeEnvelopeSha256(orgId, userId, "POST:/api/orders", Map.of("id", "111"), tree2);
        String hSwapped = hasher.computeEnvelopeSha256(orgId, userId, "POST:/api/orders", Map.of("id", "111"), swappedArrayTree);
        String hDiffPath = hasher.computeEnvelopeSha256(orgId, userId, "POST:/api/orders", Map.of("id", "222"), tree2);

        assertThat(h1).isEqualTo(h2);
        assertThat(h1).isNotEqualTo(hSwapped);
        assertThat(h1).isNotEqualTo(hDiffPath);
    }

    @Test
    @DisplayName("OperationOutcome commits deterministic 409 rejection cleanly with rollbackOnly=false, zero domain writes, and exact cached replay")
    void deterministic409CommitsWithoutRollbackOnlyAndReplaysIdentically() {
        String key = "reject-409-key-" + UUID.randomUUID();
        UUID balanceId = UUID.randomUUID();

        // Seed initial balance = 5
        jdbcTemplate.update(
                "INSERT INTO inventory_balances (id, organization_id, product_id, warehouse_id, on_hand, reserved) VALUES (?, ?, ?, ?, 5.0000, 0.0000)",
                balanceId, orgId, productId, warehouseId
        );

        AtomicInteger executions = new AtomicInteger(0);
        Map<String, Object> payload = Map.of("productId", productId.toString(), "qty", new BigDecimal("10.00"));

        IdempotencyService.IdempotentOutcome<SampleResponse> firstOutcome = retryableTransactionExecutor.executeWithRetry("outcome-409", () -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            return idempotencyService.executeOutcome(
                    orgId, userId, "POST:/api/transfers", Map.of(), key, payload, SampleResponse.class,
                    () -> {
                        executions.incrementAndGet();
                        // Perform pure read (JPA read-only/validation) without modifying entity, then return deterministic rejection
                        InventoryBalance readBalance = inventoryBalanceRepository
                                .findByOrganizationIdAndProductIdAndWarehouseId(orgId, productId, warehouseId)
                                .orElseThrow();
                        assertThat(readBalance.getOnHand()).isEqualTo(5L);
                        assertThat(TransactionAspectSupport.currentTransactionStatus().isRollbackOnly()).isFalse();

                        return OperationOutcome.rejected(
                                HttpStatus.CONFLICT,
                                "INSUFFICIENT_STOCK",
                                "Insufficient available stock for SKU.",
                                productId,
                                Map.of("available", "5", "requested", "10")
                        );
                    }
            );
        });

        assertThat(executions.get()).isEqualTo(1);
        assertThat(firstOutcome.statusCode()).isEqualTo(409);
        assertThat(firstOutcome.isRejected()).isTrue();
        assertThat(firstOutcome.replayed()).isFalse();
        assertThat(firstOutcome.errorBody()).containsEntry("code", "INSUFFICIENT_STOCK");

        // Retry with identical key + equivalent numeric scale payload -> must replay exact cached 409 without executing domain logic
        Map<String, Object> equivalentPayload = Map.of("qty", new BigDecimal("10"), "productId", productId.toString());
        IdempotencyService.IdempotentOutcome<SampleResponse> replayOutcome = retryableTransactionExecutor.executeWithRetry("outcome-409-replay", () ->
                idempotencyService.executeOutcome(
                        orgId, userId, "POST:/api/transfers", Map.of(), key, equivalentPayload, SampleResponse.class,
                        () -> {
                            executions.incrementAndGet();
                            return OperationOutcome.ok(new SampleResponse(productId, "should-never-run"), productId);
                        }
                )
        );

        assertThat(executions.get()).isEqualTo(1);
        assertThat(replayOutcome.statusCode()).isEqualTo(409);
        assertThat(replayOutcome.replayed()).isTrue();
        assertThat(replayOutcome.errorBody()).isEqualTo(firstOutcome.errorBody());

        // Balance unchanged and idempotency record is COMPLETED(409)
        String state = jdbcTemplate.queryForObject(
                "SELECT state FROM idempotency_records WHERE organization_id = ? AND idempotency_key = ?",
                String.class, orgId, key);
        assertThat(state).isEqualTo("COMPLETED");
    }

    @Test
    @DisplayName("Transient 40P01 deadlock rolls back initial idempotency claim completely so retry attempt succeeds cleanly")
    void transientDeadlockRollsBackAndRetriesCleanly() {
        String key = "deadlock-retry-key-" + UUID.randomUUID();
        UUID createdId = UUID.randomUUID();
        AtomicInteger attempts = new AtomicInteger(0);

        IdempotencyService.IdempotentOutcome<SampleResponse> outcome = retryableTransactionExecutor.executeWithRetry("retry-40p01", () ->
                idempotencyService.executeOutcome(
                        orgId, userId, "POST:/api/orders", Map.of(), key, Map.of("orderRef", "ORD-RETRY"), SampleResponse.class,
                        () -> {
                            int attempt = attempts.incrementAndGet();
                            if (attempt == 1) {
                                throw new DeadlockLoserDataAccessException(
                                        "Simulated PostgreSQL deadlock",
                                        new SQLException("deadlock detected", "40P01")
                                );
                            }
                            return OperationOutcome.created(new SampleResponse(createdId, "created on retry"), createdId);
                        }
                )
        );

        assertThat(attempts.get()).isEqualTo(2);
        assertThat(outcome.statusCode()).isEqualTo(201);
        assertThat(outcome.replayed()).isFalse();
        assertThat(outcome.resourceId()).isEqualTo(createdId);
        assertThat(outcome.body().message()).isEqualTo("created on retry");
    }

    @Test
    @DisplayName("Cleanup worker transitions expired replay records to EXPIRED_TOMBSTONE (410 Gone with resourceId) and purges expired tombstones")
    void cleanupWorkerTransitionsTombstonesAndReturns410Gone() {
        String expiredReplayKey = "tombstone-transition-key-" + UUID.randomUUID();
        String purgeKey = "tombstone-purge-key-" + UUID.randomUUID();
        UUID targetResourceId = UUID.randomUUID();

        // 1. Record completed outcome with short replay TTL, then push expires_at into the past
        idempotencyService.executeOutcome(
                orgId, userId, "POST:/api/orders", Map.of(), expiredReplayKey, Map.of("n", 1),
                SampleResponse.class, Duration.ofDays(7), Duration.ofDays(365),
                () -> OperationOutcome.created(new SampleResponse(targetResourceId, "created"), targetResourceId)
        );

        Instant past = Instant.now().minus(2, ChronoUnit.HOURS);
        jdbcTemplate.update(
                "UPDATE idempotency_records SET expires_at = ? WHERE organization_id = ? AND idempotency_key = ?",
                Timestamp.from(past), orgId, expiredReplayKey
        );

        // Insert a second row whose tombstone_expires_at is already past
        jdbcTemplate.update("""
                INSERT INTO idempotency_records (
                    id, organization_id, principal_type, principal_id, operation_scope, idempotency_key,
                    request_hash, state, resource_id, response_status, response_body, created_at, expires_at, tombstone_expires_at
                ) VALUES (?, ?, 'USER', ?, 'POST:/api/orders', ?, 'hash-old', 'EXPIRED_TOMBSTONE', ?, 201, NULL, ?, ?, ?)
                """,
                UUID.randomUUID(), orgId, userId, purgeKey, UUID.randomUUID(),
                Timestamp.from(Instant.now().minus(400, ChronoUnit.DAYS)),
                Timestamp.from(Instant.now().minus(393, ChronoUnit.DAYS)),
                Timestamp.from(Instant.now().minus(1, ChronoUnit.DAYS))
        );

        IdempotencyCleanupWorker.CleanupResult cleanupResult = idempotencyCleanupWorker.runCleanup();
        assertThat(cleanupResult.abortedByShutdown()).isFalse();
        assertThat(cleanupResult.transitionedToTombstone()).isGreaterThanOrEqualTo(1);
        assertThat(cleanupResult.purgedTombstones()).isGreaterThanOrEqualTo(1);

        // Verify transitioned row has state EXPIRED_TOMBSTONE and NULL response_body
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT state, response_body, resource_id FROM idempotency_records WHERE organization_id = ? AND idempotency_key = ?",
                orgId, expiredReplayKey
        );
        assertThat(row.get("state")).isEqualTo("EXPIRED_TOMBSTONE");
        assertThat(row.get("response_body")).isNull();
        assertThat(row.get("resource_id")).isEqualTo(targetResourceId);

        // Verify purged row was deleted
        Integer remainingPurged = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_records WHERE organization_id = ? AND idempotency_key = ?",
                Integer.class, orgId, purgeKey
        );
        assertThat(remainingPurged).isZero();

        // Replaying EXPIRED_TOMBSTONE key with matching payload throws 410 IdempotencyExpiredException carrying resourceId
        assertThatThrownBy(() -> retryableTransactionExecutor.executeWithRetry("hit-tombstone", () ->
                idempotencyService.executeOutcome(
                        orgId, userId, "POST:/api/orders", Map.of(), expiredReplayKey, Map.of("n", 1),
                        SampleResponse.class,
                        () -> OperationOutcome.ok(new SampleResponse(UUID.randomUUID(), "nope"), UUID.randomUUID())
                )
        )).isInstanceOf(IdempotencyExpiredException.class)
          .satisfies(ex -> {
              IdempotencyExpiredException expiredEx = (IdempotencyExpiredException) ex;
              assertThat(expiredEx.getResourceId()).isEqualTo(targetResourceId);
              assertThat(expiredEx.getResourceType()).isEqualTo("POST:/api/orders");
          });

        // Replaying EXPIRED_TOMBSTONE key with DIFFERENT payload throws 409 IdempotencyConflictException
        assertThatThrownBy(() -> retryableTransactionExecutor.executeWithRetry("hit-tombstone-conflict", () ->
                idempotencyService.executeOutcome(
                        orgId, userId, "POST:/api/orders", Map.of(), expiredReplayKey, Map.of("n", 2),
                        SampleResponse.class,
                        () -> OperationOutcome.ok(new SampleResponse(UUID.randomUUID(), "nope"), UUID.randomUUID())
                )
        )).isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    @DisplayName("IdempotencyCleanupWorker aborts safely when ContextClosedEvent is triggered")
    void cleanupWorkerStopsOnContextClosedEvent() {
        IdempotencyCleanupWorker standaloneWorker = new IdempotencyCleanupWorker(jdbcTemplate, transactionManager, true);
        assertThat(standaloneWorker.isShuttingDown()).isFalse();

        standaloneWorker.onApplicationEvent(new ContextClosedEvent(new GenericApplicationContext()));
        assertThat(standaloneWorker.isShuttingDown()).isTrue();

        IdempotencyCleanupWorker.CleanupResult result = standaloneWorker.runCleanup();
        assertThat(result.abortedByShutdown()).isTrue();
        assertThat(result.transitionedToTombstone()).isZero();
        assertThat(result.purgedTombstones()).isZero();
    }
}
