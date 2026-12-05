package com.stockguard.infrastructure;

import com.stockguard.inventory.domain.InventoryBalance;
import com.stockguard.inventory.repository.InventoryBalanceRepository;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("dev")
class DatabaseV5SchemaIntegrityIntegrationTest {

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
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.flyway.locations", () -> "classpath:db/migration");
        registry.add("stockguard.security.bootstrap.enabled", () -> "false");
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private Flyway flyway;

    @Autowired
    private InventoryBalanceRepository inventoryBalanceRepository;

    private record TenantFixture(UUID orgId, UUID userId, UUID prodDiscreteId, UUID prodFractionalId, UUID whId, UUID whDestId) {}

    private TenantFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = createTenantFixture("V5_" + UUID.randomUUID().toString().substring(0, 6));
    }

    private TenantFixture createTenantFixture(String prefix) {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID prodDiscreteId = UUID.randomUUID();
        UUID prodFractionalId = UUID.randomUUID();
        UUID whId = UUID.randomUUID();
        UUID whDestId = UUID.randomUUID();

        String email = prefix.toLowerCase() + "@example.com";
        String discreteSku = (prefix + "-UNIT").toUpperCase();
        String fractionalSku = (prefix + "-KG").toUpperCase();
        String code1 = (prefix + "-WH1").toUpperCase();
        String code2 = (prefix + "-WH2").toUpperCase();

        jdbcTemplate.update("INSERT INTO organizations (id, name) VALUES (?, ?)", orgId, "Org " + prefix);
        jdbcTemplate.update("INSERT INTO users (id, email, normalized_email, password_hash) VALUES (?, ?, ?, ?)",
                userId, email, email.toLowerCase(), "hash");
        jdbcTemplate.update("INSERT INTO organization_memberships (id, organization_id, user_id, role, active) VALUES (?, ?, ?, 'ADMIN', true)",
                UUID.randomUUID(), orgId, userId);
        jdbcTemplate.update(
                "INSERT INTO products (id, organization_id, sku, normalized_sku, name, base_uom, allow_fractional, reorder_threshold) VALUES (?, ?, ?, ?, ?, 'PCS', FALSE, 5)",
                prodDiscreteId, orgId, discreteSku, discreteSku, "Discrete Item");
        jdbcTemplate.update(
                "INSERT INTO products (id, organization_id, sku, normalized_sku, name, base_uom, allow_fractional, reorder_threshold) VALUES (?, ?, ?, ?, ?, 'KG', TRUE, 2.2500)",
                prodFractionalId, orgId, fractionalSku, fractionalSku, "Bulk Flour");
        jdbcTemplate.update(
                "INSERT INTO warehouses (id, organization_id, code, normalized_code, name, priority) VALUES (?, ?, ?, ?, ?, 1)",
                whId, orgId, code1, code1, "Primary Warehouse");
        jdbcTemplate.update(
                "INSERT INTO warehouses (id, organization_id, code, normalized_code, name, priority) VALUES (?, ?, ?, ?, ?, 2)",
                whDestId, orgId, code2, code2, "Secondary Warehouse");

        return new TenantFixture(orgId, userId, prodDiscreteId, prodFractionalId, whId, whDestId);
    }

    private void assertSqlState(Runnable action, String expectedSqlState) {
        assertThatThrownBy(action::run)
                .isInstanceOf(DataAccessException.class)
                .satisfies(ex -> {
                    SQLException sqlEx = findSqlException(ex);
                    assertThat((Throwable) sqlEx).isNotNull();
                    assertThat(sqlEx.getSQLState()).isEqualTo(expectedSqlState);
                });
    }

    private SQLException findSqlException(Throwable t) {
        while (t != null) {
            if (t instanceof SQLException sqlEx) {
                return sqlEx;
            }
            t = t.getCause();
        }
        return null;
    }

    @Test
    @DisplayName("Flyway executes V1 through V5.1 cleanly and defaults new org settings to INR / Asia/Kolkata")
    void flywayMetadataAndNewOrgDefaults() {
        MigrationInfo current = flyway.info().current();
        assertThat(current).isNotNull();
        assertThat(current.getVersion().getVersion()).isEqualTo("5.1");
        assertThat(flyway.info().applied()).hasSize(6);

        String currency = jdbcTemplate.queryForObject(
                "SELECT default_currency FROM organizations WHERE id = ?",
                String.class,
                fixture.orgId());
        String timezone = jdbcTemplate.queryForObject(
                "SELECT timezone FROM organizations WHERE id = ?",
                String.class,
                fixture.orgId());

        assertThat(currency).isEqualTo("INR");
        assertThat(timezone).isEqualTo("Asia/Kolkata");
    }

    @Nested
    @DisplayName("1. Decimal Quantities & Product Fractional Policy Triggers (stockguard_app)")
    class FractionalPolicyTests {

        @Test
        @DisplayName("Permits 12.5000 decimal persistence across balance, ledger, order item, reservation allocation, transfer item, and discrepancy")
        void permitsDecimalQuantitiesForFractionalSku() {
            BigDecimal qty = new BigDecimal("12.5000");
            BigDecimal reservedQty = new BigDecimal("3.2500");

            jdbcTemplate.update(
                    "INSERT INTO inventory_balances (id, organization_id, product_id, warehouse_id, on_hand, reserved) VALUES (?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID(), fixture.orgId(), fixture.prodFractionalId(), fixture.whId(), qty, reservedQty);

            InventoryBalance jpaLoaded = inventoryBalanceRepository
                    .findByOrganizationIdAndProductIdAndWarehouseId(fixture.orgId(), fixture.prodFractionalId(), fixture.whId())
                    .orElseThrow();
            assertThat(jpaLoaded.getOnHandDecimal()).isEqualByComparingTo("12.5000");
            assertThat(jpaLoaded.getReservedDecimal()).isEqualByComparingTo("3.2500");

            UUID txId = UUID.randomUUID();
            jdbcTemplate.update("INSERT INTO inventory_transactions (id, organization_id, transaction_type) VALUES (?, ?, 'RECEIPT')",
                    txId, fixture.orgId());
            jdbcTemplate.update(
                    "INSERT INTO inventory_ledger_entries (id, organization_id, transaction_id, entry_number, product_id, warehouse_id, on_hand_delta, reserved_delta) VALUES (?, ?, ?, 1, ?, ?, ?, 0)",
                    UUID.randomUUID(), fixture.orgId(), txId, fixture.prodFractionalId(), fixture.whId(), qty);

            UUID orderId = UUID.randomUUID();
            UUID orderItemId = UUID.randomUUID();
            jdbcTemplate.update("INSERT INTO orders (id, organization_id, order_number, status) VALUES (?, ?, ?, 'PENDING')",
                    orderId, fixture.orgId(), "ORD-" + UUID.randomUUID().toString().substring(0, 8));
            jdbcTemplate.update(
                    "INSERT INTO order_items (id, organization_id, order_id, line_number, product_id, sku_snapshot, name_snapshot, uom_snapshot, quantity, unit_price) VALUES (?, ?, ?, 1, ?, 'FLOUR', 'Bulk Flour', 'KG', ?, 45.0000)",
                    orderItemId, fixture.orgId(), orderId, fixture.prodFractionalId(), reservedQty);

            UUID reservationId = UUID.randomUUID();
            jdbcTemplate.update("INSERT INTO reservations (id, organization_id, order_id, status) VALUES (?, ?, ?, 'ACTIVE')",
                    reservationId, fixture.orgId(), orderId);
            jdbcTemplate.update(
                    "INSERT INTO reservation_allocations (id, organization_id, reservation_id, order_id, order_item_id, product_id, warehouse_id, quantity) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID(), fixture.orgId(), reservationId, orderId, orderItemId, fixture.prodFractionalId(), fixture.whId(), reservedQty);

            UUID transferId = UUID.randomUUID();
            jdbcTemplate.update(
                    "INSERT INTO transfers (id, organization_id, source_warehouse_id, destination_warehouse_id) VALUES (?, ?, ?, ?)",
                    transferId, fixture.orgId(), fixture.whId(), fixture.whDestId());
            jdbcTemplate.update(
                    "INSERT INTO transfer_items (id, organization_id, transfer_id, product_id, quantity) VALUES (?, ?, ?, ?, ?)",
                    UUID.randomUUID(), fixture.orgId(), transferId, fixture.prodFractionalId(), new BigDecimal("1.7500"));

            jdbcTemplate.update(
                    "INSERT INTO reconciliation_discrepancies (id, organization_id, product_id, warehouse_id, discrepancy_type, observed_balance_on_hand, observed_ledger_on_hand, observed_balance_reserved, observed_ledger_reserved) VALUES (?, ?, ?, ?, 'DELTA_MISMATCH', 12.5000, 12.2500, 3.2500, 3.2500)",
                    UUID.randomUUID(), fixture.orgId(), fixture.prodFractionalId(), fixture.whId());

            BigDecimal recordedOrderQty = jdbcTemplate.queryForObject(
                    "SELECT quantity FROM order_items WHERE id = ?",
                    BigDecimal.class,
                    orderItemId);
            assertThat(recordedOrderQty).isEqualByComparingTo("3.2500");
        }

        @Test
        @DisplayName("Rejects 0.5 fractional writes for discrete SKU across products and child tables with SQLSTATE 23514")
        void rejectsFractionalWritesOnDiscreteSku() {
            BigDecimal half = new BigDecimal("0.5000");

            assertSqlState(() -> jdbcTemplate.update(
                    "UPDATE products SET reorder_threshold = ? WHERE id = ?",
                    half, fixture.prodDiscreteId()), "23514");

            assertSqlState(() -> jdbcTemplate.update(
                    "INSERT INTO inventory_balances (id, organization_id, product_id, warehouse_id, on_hand, reserved) VALUES (?, ?, ?, ?, ?, 0)",
                    UUID.randomUUID(), fixture.orgId(), fixture.prodDiscreteId(), fixture.whId(), half), "23514");

            UUID txId = UUID.randomUUID();
            jdbcTemplate.update("INSERT INTO inventory_transactions (id, organization_id, transaction_type) VALUES (?, ?, 'RECEIPT')",
                    txId, fixture.orgId());
            assertSqlState(() -> jdbcTemplate.update(
                    "INSERT INTO inventory_ledger_entries (id, organization_id, transaction_id, entry_number, product_id, warehouse_id, on_hand_delta, reserved_delta) VALUES (?, ?, ?, 1, ?, ?, ?, 0)",
                    UUID.randomUUID(), fixture.orgId(), txId, fixture.prodDiscreteId(), fixture.whId(), half), "23514");

            UUID orderId = UUID.randomUUID();
            UUID orderItemId = UUID.randomUUID();
            jdbcTemplate.update("INSERT INTO orders (id, organization_id, order_number, status) VALUES (?, ?, ?, 'PENDING')",
                    orderId, fixture.orgId(), "ORD-D-" + UUID.randomUUID().toString().substring(0, 8));
            assertSqlState(() -> jdbcTemplate.update(
                    "INSERT INTO order_items (id, organization_id, order_id, line_number, product_id, sku_snapshot, name_snapshot, uom_snapshot, quantity, unit_price) VALUES (?, ?, ?, 1, ?, 'UNIT', 'Discrete Item', 'PCS', ?, 10.0000)",
                    orderItemId, fixture.orgId(), orderId, fixture.prodDiscreteId(), half), "23514");

            // Insert valid whole-number order_item and reservation so allocation FK is satisfied before testing allocation trigger
            jdbcTemplate.update(
                    "INSERT INTO order_items (id, organization_id, order_id, line_number, product_id, sku_snapshot, name_snapshot, uom_snapshot, quantity, unit_price) VALUES (?, ?, ?, 1, ?, 'UNIT', 'Discrete Item', 'PCS', 1, 10.0000)",
                    orderItemId, fixture.orgId(), orderId, fixture.prodDiscreteId());
            UUID reservationId = UUID.randomUUID();
            jdbcTemplate.update("INSERT INTO reservations (id, organization_id, order_id, status) VALUES (?, ?, ?, 'ACTIVE')",
                    reservationId, fixture.orgId(), orderId);
            assertSqlState(() -> jdbcTemplate.update(
                    "INSERT INTO reservation_allocations (id, organization_id, reservation_id, order_id, order_item_id, product_id, warehouse_id, quantity) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID(), fixture.orgId(), reservationId, orderId, orderItemId, fixture.prodDiscreteId(), fixture.whId(), half), "23514");

            UUID transferId = UUID.randomUUID();
            jdbcTemplate.update(
                    "INSERT INTO transfers (id, organization_id, source_warehouse_id, destination_warehouse_id) VALUES (?, ?, ?, ?)",
                    transferId, fixture.orgId(), fixture.whId(), fixture.whDestId());
            assertSqlState(() -> jdbcTemplate.update(
                    "INSERT INTO transfer_items (id, organization_id, transfer_id, product_id, quantity) VALUES (?, ?, ?, ?, ?)",
                    UUID.randomUUID(), fixture.orgId(), transferId, fixture.prodDiscreteId(), half), "23514");

            assertSqlState(() -> jdbcTemplate.update(
                    "INSERT INTO reconciliation_discrepancies (id, organization_id, product_id, warehouse_id, discrepancy_type, observed_balance_on_hand, observed_ledger_on_hand, observed_balance_reserved, observed_ledger_reserved) VALUES (?, ?, ?, ?, 'DELTA_MISMATCH', 1.5000, 1.0000, 0, 0)",
                    UUID.randomUUID(), fixture.orgId(), fixture.prodDiscreteId(), fixture.whId()), "23514");
        }
    }

    @Nested
    @DisplayName("2. UOM Immutability, Partial Unique Indexes & Idempotency States")
    class ImmutabilityAndIndexesTests {

        @Test
        @DisplayName("Rejects changing base_uom or allow_fractional with SQLSTATE 23001 once history exists, while permitting edits on unused SKU")
        void uomImmutabilityAfterHistoryExists() {
            // Unused product may change UOM & fractional policy freely
            jdbcTemplate.update(
                    "UPDATE products SET base_uom = 'BOX', allow_fractional = TRUE WHERE id = ?",
                    fixture.prodDiscreteId());

            UUID orderId = UUID.randomUUID();
            jdbcTemplate.update("INSERT INTO orders (id, organization_id, order_number, status) VALUES (?, ?, ?, 'PENDING')",
                    orderId, fixture.orgId(), "ORD-U-" + UUID.randomUUID().toString().substring(0, 8));
            jdbcTemplate.update(
                    "INSERT INTO order_items (id, organization_id, order_id, line_number, product_id, sku_snapshot, name_snapshot, uom_snapshot, quantity, unit_price) VALUES (?, ?, ?, 1, ?, 'BOX-1', 'Item', 'BOX', 2.0000, 5.0000)",
                    UUID.randomUUID(), fixture.orgId(), orderId, fixture.prodDiscreteId());

            assertSqlState(() -> jdbcTemplate.update(
                    "UPDATE products SET base_uom = 'KG' WHERE id = ?",
                    fixture.prodDiscreteId()), "23001");

            assertSqlState(() -> jdbcTemplate.update(
                    "UPDATE products SET allow_fractional = FALSE WHERE id = ?",
                    fixture.prodDiscreteId()), "23001");

            // Also verify ledger-only history locks fractional SKU mutation
            UUID txId = UUID.randomUUID();
            jdbcTemplate.update("INSERT INTO inventory_transactions (id, organization_id, transaction_type) VALUES (?, ?, 'RECEIPT')",
                    txId, fixture.orgId());
            jdbcTemplate.update(
                    "INSERT INTO inventory_ledger_entries (id, organization_id, transaction_id, entry_number, product_id, warehouse_id, on_hand_delta, reserved_delta) VALUES (?, ?, ?, 1, ?, ?, 5.5000, 0)",
                    UUID.randomUUID(), fixture.orgId(), txId, fixture.prodFractionalId(), fixture.whId());

            assertSqlState(() -> jdbcTemplate.update(
                    "UPDATE products SET base_uom = 'G' WHERE id = ?",
                    fixture.prodFractionalId()), "23001");
        }

        @Test
        @DisplayName("Partial unique indexes allow released/expired reservations and cancelled external order references to be re-issued")
        void partialUniqueIndexesPermitLifecycleReuse() {
            UUID orderId = UUID.randomUUID();
            jdbcTemplate.update(
                    "INSERT INTO orders (id, organization_id, order_number, external_order_reference, status) VALUES (?, ?, ?, ?, 'CANCELLED')",
                    orderId, fixture.orgId(), "ORD-C1", "EXT-REUSE-1");

            // Same external reference on a new active order succeeds because prior order is CANCELLED
            UUID activeOrderId = UUID.randomUUID();
            jdbcTemplate.update(
                    "INSERT INTO orders (id, organization_id, order_number, external_order_reference, status) VALUES (?, ?, ?, ?, 'PENDING')",
                    activeOrderId, fixture.orgId(), "ORD-A1", "EXT-REUSE-1");

            // Duplicate active external reference rejects with 23505
            assertSqlState(() -> jdbcTemplate.update(
                    "INSERT INTO orders (id, organization_id, order_number, external_order_reference, status) VALUES (?, ?, ?, ?, 'CONFIRMED')",
                    UUID.randomUUID(), fixture.orgId(), "ORD-A2", "EXT-REUSE-1"), "23505");

            // Reservation history (EXPIRED + ACTIVE) on the same order succeeds
            jdbcTemplate.update("INSERT INTO reservations (id, organization_id, order_id, status) VALUES (?, ?, ?, 'EXPIRED')",
                    UUID.randomUUID(), fixture.orgId(), activeOrderId);
            jdbcTemplate.update("INSERT INTO reservations (id, organization_id, order_id, status) VALUES (?, ?, ?, 'RELEASED')",
                    UUID.randomUUID(), fixture.orgId(), activeOrderId);
            jdbcTemplate.update("INSERT INTO reservations (id, organization_id, order_id, status) VALUES (?, ?, ?, 'ACTIVE')",
                    UUID.randomUUID(), fixture.orgId(), activeOrderId);

            // Second ACTIVE reservation on same order fails 23505
            assertSqlState(() -> jdbcTemplate.update(
                    "INSERT INTO reservations (id, organization_id, order_id, status) VALUES (?, ?, ?, 'ACTIVE')",
                    UUID.randomUUID(), fixture.orgId(), activeOrderId), "23505");
        }

        @Test
        @DisplayName("Idempotency state check accepts EXPIRED_TOMBSTONE with status & NULL body and rejects COMPLETED with NULL body")
        void idempotencyTombstoneAndStateConstraints() {
            jdbcTemplate.update(
                    "INSERT INTO idempotency_records (id, organization_id, principal_type, principal_id, operation_scope, idempotency_key, request_hash, state, resource_id, response_status, response_body, expires_at, tombstone_expires_at) VALUES (?, ?, 'USER', ?, 'POST:/api/orders', ?, 'hash-tombstone', 'EXPIRED_TOMBSTONE', ?, 409, NULL, CURRENT_TIMESTAMP - INTERVAL '1 day', CURRENT_TIMESTAMP + INTERVAL '300 days')",
                    UUID.randomUUID(), fixture.orgId(), fixture.userId(), "TOMB-KEY-1", UUID.randomUUID());

            assertSqlState(() -> jdbcTemplate.update(
                    "INSERT INTO idempotency_records (id, organization_id, principal_type, principal_id, operation_scope, idempotency_key, request_hash, state, response_status, response_body, expires_at) VALUES (?, ?, 'USER', ?, 'POST:/api/orders', ?, 'hash-bad', 'COMPLETED', 200, NULL, CURRENT_TIMESTAMP + INTERVAL '7 days')",
                    UUID.randomUUID(), fixture.orgId(), fixture.userId(), "BAD-KEY-1"), "23514");
        }
    }

    @Test
    @DisplayName("Seeded V4 database upgrades cleanly to V5 and V5.1 with lossless NUMERIC(19,4) backfill and org USD retention")
    void seededV4ToV5MigrationPreservesData() {
        try (PostgreSQLContainer<?> upgradePostgres = new PostgreSQLContainer<>("postgres:16-alpine")
                .withDatabaseName("stockguard_upgrade")
                .withUsername("test_user")
                .withPassword("test_pass")) {
            upgradePostgres.start();

            // 1. Migrate to V4 baseline
            Flyway v4Flyway = Flyway.configure()
                    .dataSource(upgradePostgres.getJdbcUrl(), upgradePostgres.getUsername(), upgradePostgres.getPassword())
                    .locations("classpath:db/migration")
                    .target("4")
                    .load();
            v4Flyway.migrate();

            JdbcTemplate upgradeJdbc = new JdbcTemplate(
                    new org.springframework.jdbc.datasource.SingleConnectionDataSource(
                            upgradePostgres.getJdbcUrl(),
                            upgradePostgres.getUsername(),
                            upgradePostgres.getPassword(),
                            true
                    )
            );

            UUID orgId = UUID.randomUUID();
            UUID userId = UUID.randomUUID();
            UUID prodId = UUID.randomUUID();
            UUID wh1Id = UUID.randomUUID();
            UUID wh2Id = UUID.randomUUID();
            UUID orderId = UUID.randomUUID();
            UUID orderItemId = UUID.randomUUID();
            UUID resId = UUID.randomUUID();
            UUID txId = UUID.randomUUID();
            UUID transferId = UUID.randomUUID();
            UUID idempCompletedId = UUID.randomUUID();
            UUID idempPendingId = UUID.randomUUID();

            upgradeJdbc.update("INSERT INTO organizations (id, name) VALUES (?, ?)", orgId, "Legacy Org");
            upgradeJdbc.update("INSERT INTO users (id, email, normalized_email) VALUES (?, 'legacy@example.com', 'legacy@example.com')", userId);
            upgradeJdbc.update("INSERT INTO organization_memberships (organization_id, user_id, role) VALUES (?, ?, 'ADMIN')", orgId, userId);
            upgradeJdbc.update("INSERT INTO products (id, organization_id, sku, normalized_sku, name) VALUES (?, ?, 'LEG-1', 'LEG-1', 'Legacy SKU')", prodId, orgId);
            upgradeJdbc.update("INSERT INTO warehouses (id, organization_id, code, normalized_code, name, priority) VALUES (?, ?, 'W1', 'W1', 'Wh 1', 1)", wh1Id, orgId);
            upgradeJdbc.update("INSERT INTO warehouses (id, organization_id, code, normalized_code, name, priority) VALUES (?, ?, 'W2', 'W2', 'Wh 2', 2)", wh2Id, orgId);

            upgradeJdbc.update("INSERT INTO inventory_balances (id, organization_id, product_id, warehouse_id, on_hand, reserved) VALUES (?, ?, ?, ?, 100, 25)",
                    UUID.randomUUID(), orgId, prodId, wh1Id);
            upgradeJdbc.update("INSERT INTO inventory_transactions (id, organization_id, transaction_type) VALUES (?, ?, 'RECEIPT')", txId, orgId);
            upgradeJdbc.update("INSERT INTO inventory_ledger_entries (id, organization_id, transaction_id, entry_number, product_id, warehouse_id, on_hand_delta, reserved_delta) VALUES (?, ?, ?, 1, ?, ?, 100, 25)",
                    UUID.randomUUID(), orgId, txId, prodId, wh1Id);

            upgradeJdbc.update("INSERT INTO orders (id, organization_id, order_number, external_order_reference, status) VALUES (?, ?, 'LEG-ORD-1', 'LEG-EXT-1', 'CONFIRMED')",
                    orderId, orgId);
            upgradeJdbc.update("INSERT INTO order_items (id, organization_id, order_id, line_number, product_id, sku_snapshot, name_snapshot, quantity, unit_price) VALUES (?, ?, ?, 1, ?, 'LEG-1', 'Legacy SKU', 25, 19.95)",
                    orderItemId, orgId, orderId, prodId);
            upgradeJdbc.update("INSERT INTO reservations (id, organization_id, order_id, status) VALUES (?, ?, ?, 'EXPIRED')", resId, orgId, orderId);
            upgradeJdbc.update("INSERT INTO reservation_allocations (id, organization_id, reservation_id, order_id, order_item_id, product_id, warehouse_id, quantity) VALUES (?, ?, ?, ?, ?, ?, ?, 25)",
                    UUID.randomUUID(), orgId, resId, orderId, orderItemId, prodId, wh1Id);

            upgradeJdbc.update("INSERT INTO transfers (id, organization_id, source_warehouse_id, destination_warehouse_id) VALUES (?, ?, ?, ?)",
                    transferId, orgId, wh1Id, wh2Id);
            upgradeJdbc.update("INSERT INTO transfer_items (id, organization_id, transfer_id, product_id, quantity) VALUES (?, ?, ?, ?, 10)",
                    UUID.randomUUID(), orgId, transferId, prodId);

            upgradeJdbc.update("INSERT INTO reconciliation_discrepancies (id, organization_id, product_id, warehouse_id, discrepancy_type, observed_balance_on_hand, observed_ledger_on_hand, observed_balance_reserved, observed_ledger_reserved) VALUES (?, ?, ?, ?, 'DELTA_MISMATCH', 100, 99, 25, 25)",
                    UUID.randomUUID(), orgId, prodId, wh1Id);

            Timestamp expiresAt = Timestamp.from(Instant.now().plus(7, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS));
            upgradeJdbc.update("INSERT INTO idempotency_records (id, organization_id, principal_type, principal_id, operation_scope, idempotency_key, request_hash, response_status, response_body, expires_at) VALUES (?, ?, 'USER', ?, 'POST:/api/orders', 'LEG-KEY-DONE', 'h1', 201, '{\"ok\":true}'::jsonb, ?)",
                    idempCompletedId, orgId, userId, expiresAt);
            upgradeJdbc.update("INSERT INTO idempotency_records (id, organization_id, principal_type, principal_id, operation_scope, idempotency_key, request_hash, expires_at) VALUES (?, ?, 'USER', ?, 'POST:/api/orders', 'LEG-KEY-PROG', 'h2', ?)",
                    idempPendingId, orgId, userId, expiresAt);

            // 2. Upgrade to V5.1
            Flyway v51Flyway = Flyway.configure()
                    .dataSource(upgradePostgres.getJdbcUrl(), upgradePostgres.getUsername(), upgradePostgres.getPassword())
                    .locations("classpath:db/migration")
                    .target("5.1")
                    .load();
            v51Flyway.migrate();

            assertThat(v51Flyway.info().current().getVersion().getVersion()).isEqualTo("5.1");

            // Verify legacy org got 'USD' and 'Asia/Kolkata' while newly inserted org defaults to 'INR'
            assertThat(upgradeJdbc.queryForObject("SELECT default_currency FROM organizations WHERE id = ?", String.class, orgId))
                    .isEqualTo("USD");
            assertThat(upgradeJdbc.queryForObject("SELECT timezone FROM organizations WHERE id = ?", String.class, orgId))
                    .isEqualTo("Asia/Kolkata");

            UUID newOrgId = UUID.randomUUID();
            upgradeJdbc.update("INSERT INTO organizations (id, name) VALUES (?, ?)", newOrgId, "Post-V5 Org");
            assertThat(upgradeJdbc.queryForObject("SELECT default_currency FROM organizations WHERE id = ?", String.class, newOrgId))
                    .isEqualTo("INR");

            // Verify lossless widening and UOM defaults
            assertThat(upgradeJdbc.queryForObject("SELECT base_uom FROM products WHERE id = ?", String.class, prodId)).isEqualTo("UNIT");
            assertThat(upgradeJdbc.queryForObject("SELECT allow_fractional FROM products WHERE id = ?", Boolean.class, prodId)).isFalse();
            assertThat(upgradeJdbc.queryForObject("SELECT on_hand FROM inventory_balances WHERE product_id = ?", BigDecimal.class, prodId))
                    .isEqualByComparingTo("100.0000");
            assertThat(upgradeJdbc.queryForObject("SELECT quantity FROM order_items WHERE id = ?", BigDecimal.class, orderItemId))
                    .isEqualByComparingTo("25.0000");
            assertThat(upgradeJdbc.queryForObject("SELECT uom_snapshot FROM order_items WHERE id = ?", String.class, orderItemId))
                    .isEqualTo("UNIT");

            // Verify idempotency backfill states
            assertThat(upgradeJdbc.queryForObject("SELECT state FROM idempotency_records WHERE id = ?", String.class, idempCompletedId))
                    .isEqualTo("COMPLETED");
            assertThat(upgradeJdbc.queryForObject("SELECT state FROM idempotency_records WHERE id = ?", String.class, idempPendingId))
                    .isEqualTo("IN_PROGRESS");
            assertThat(upgradeJdbc.queryForObject("SELECT tombstone_expires_at > expires_at FROM idempotency_records WHERE id = ?", Boolean.class, idempCompletedId))
                    .isTrue();
        }
    }
}
