package com.stockguard.reservation.service;

import com.stockguard.audit.service.AuditLogService;
import com.stockguard.inventory.domain.InventoryBalance;
import com.stockguard.inventory.repository.JdbcInventoryOperations.ProductWarehouseKey;
import com.stockguard.order.domain.OrderStatus;
import com.stockguard.order.exception.InvalidOrderStateException;
import com.stockguard.order.repository.OrderItemRepository;
import com.stockguard.reservation.config.ReservationProperties;
import com.stockguard.reservation.domain.Reservation;
import com.stockguard.reservation.domain.ReservationAllocation;
import com.stockguard.reservation.domain.ReservationStatus;
import com.stockguard.reservation.dto.CreateReservationRequest;
import com.stockguard.reservation.dto.ReservationAllocationResponse;
import com.stockguard.reservation.dto.ReservationResponse;
import com.stockguard.reservation.repository.JdbcReservationOperations;
import com.stockguard.reservation.repository.JdbcReservationOperations.InsertedReservationHeader;
import com.stockguard.reservation.repository.JdbcReservationOperations.LockedAllocationInfo;
import com.stockguard.reservation.repository.JdbcReservationOperations.LockedOrderInfo;
import com.stockguard.reservation.repository.JdbcReservationOperations.LockedOrderItemAllocationRow;
import com.stockguard.reservation.repository.JdbcReservationOperations.LockedProductInfo;
import com.stockguard.reservation.repository.JdbcReservationOperations.LockedReservationByIdInfo;
import com.stockguard.reservation.repository.JdbcReservationOperations.LockedReservationInfo;
import com.stockguard.reservation.repository.JdbcReservationOperations.LockedWarehouseInfo;
import com.stockguard.reservation.repository.ReservationAllocationRepository;
import com.stockguard.reservation.repository.ReservationRepository;
import com.stockguard.shared.exception.InsufficientStockException;
import com.stockguard.shared.exception.InvalidOperationException;
import com.stockguard.shared.exception.ResourceNotFoundException;
import com.stockguard.shared.idempotency.IdempotencyService;
import com.stockguard.shared.idempotency.IdempotencyService.IdempotentOutcome;
import com.stockguard.shared.idempotency.OperationOutcome;
import com.stockguard.shared.transaction.RetryableTransactionExecutor;
import com.stockguard.shared.validation.NumericQuantityValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

/**
 * Service managing deterministic multi-warehouse inventory reservations and releases.
 * <p>
 * Key invariants:
 * <ul>
 *   <li>Strict canonical lock hierarchy: Order -> Reservation -> Warehouse (id ASC) -> Product (id ASC) -> Balances (product ASC, warehouse ASC).</li>
 *   <li>Business allocation priority (priority ASC, normalized_code ASC) is strictly separated from DB lock ordering.</li>
 *   <li>Missing balance rows represent zero stock; no placeholder rows are auto-created.</li>
 *   <li>Shared mutable availability map prevents double-allocation across duplicate-product order lines.</li>
 *   <li>All-or-nothing atomicity: failure leaves zero traces in reservation, allocation, balance, or ledger tables.</li>
 * </ul>
 */
@Service
public class ReservationService {

    public static final String SCOPE_ORDER_RESERVATION = "ORDER_RESERVATION";
    public static final String SCOPE_RESERVATION_RELEASE = "RESERVATION_RELEASE";

    private static final Logger log = LoggerFactory.getLogger(ReservationService.class);

    private final JdbcReservationOperations jdbcReservationOperations;
    private final ReservationRepository reservationRepository;
    private final ReservationAllocationRepository reservationAllocationRepository;
    @SuppressWarnings("unused")
    private final OrderItemRepository orderItemRepository;
    private final IdempotencyService idempotencyService;
    private final RetryableTransactionExecutor retryableTransactionExecutor;
    private final long defaultTtlMinutes;
    private final AuditLogService auditLogService;

    @Autowired
    public ReservationService(
            JdbcReservationOperations jdbcReservationOperations,
            ReservationRepository reservationRepository,
            ReservationAllocationRepository reservationAllocationRepository,
            OrderItemRepository orderItemRepository,
            IdempotencyService idempotencyService,
            RetryableTransactionExecutor retryableTransactionExecutor,
            ReservationProperties reservationProperties,
            AuditLogService auditLogService
    ) {
        this.jdbcReservationOperations = Objects.requireNonNull(jdbcReservationOperations, "jdbcReservationOperations must not be null");
        this.reservationRepository = Objects.requireNonNull(reservationRepository, "reservationRepository must not be null");
        this.reservationAllocationRepository = Objects.requireNonNull(reservationAllocationRepository, "reservationAllocationRepository must not be null");
        this.orderItemRepository = orderItemRepository;
        this.idempotencyService = Objects.requireNonNull(idempotencyService, "idempotencyService must not be null");
        this.retryableTransactionExecutor = Objects.requireNonNull(retryableTransactionExecutor, "retryableTransactionExecutor must not be null");
        Objects.requireNonNull(reservationProperties, "reservationProperties must not be null");
        if (reservationProperties.getDefaultTtlMinutes() <= 0) {
            throw new IllegalArgumentException("stockguard.reservation.default-ttl-minutes must be strictly greater than zero");
        }
        this.defaultTtlMinutes = reservationProperties.getDefaultTtlMinutes();
        this.auditLogService = Objects.requireNonNull(auditLogService, "auditLogService must not be null");
    }

    public ReservationService(
            JdbcReservationOperations jdbcReservationOperations,
            ReservationRepository reservationRepository,
            ReservationAllocationRepository reservationAllocationRepository,
            OrderItemRepository orderItemRepository,
            IdempotencyService idempotencyService,
            PlatformTransactionManager transactionManager,
            ReservationProperties reservationProperties,
            AuditLogService auditLogService
    ) {
        this(
                jdbcReservationOperations,
                reservationRepository,
                reservationAllocationRepository,
                orderItemRepository,
                idempotencyService,
                new RetryableTransactionExecutor(Objects.requireNonNull(transactionManager, "transactionManager must not be null")),
                reservationProperties,
                auditLogService
        );
    }

    public ReservationService(
            JdbcReservationOperations jdbcReservationOperations,
            ReservationRepository reservationRepository,
            ReservationAllocationRepository reservationAllocationRepository,
            OrderItemRepository orderItemRepository,
            IdempotencyService idempotencyService,
            PlatformTransactionManager transactionManager,
            long defaultTtlMinutes,
            AuditLogService auditLogService
    ) {
        this.jdbcReservationOperations = Objects.requireNonNull(jdbcReservationOperations, "jdbcReservationOperations must not be null");
        this.reservationRepository = Objects.requireNonNull(reservationRepository, "reservationRepository must not be null");
        this.reservationAllocationRepository = Objects.requireNonNull(reservationAllocationRepository, "reservationAllocationRepository must not be null");
        this.orderItemRepository = orderItemRepository;
        this.idempotencyService = Objects.requireNonNull(idempotencyService, "idempotencyService must not be null");
        this.retryableTransactionExecutor = new RetryableTransactionExecutor(
                Objects.requireNonNull(transactionManager, "transactionManager must not be null")
        );
        if (defaultTtlMinutes <= 0) {
            throw new IllegalArgumentException("stockguard.reservation.default-ttl-minutes must be strictly greater than zero");
        }
        this.defaultTtlMinutes = defaultTtlMinutes;
        this.auditLogService = Objects.requireNonNull(auditLogService, "auditLogService must not be null");
    }

    public ReservationResponse getReservation(UUID organizationId, UUID reservationId) {
        Reservation reservation = reservationRepository.findByIdAndOrganizationId(reservationId, organizationId)
                .orElseThrow(() -> new ResourceNotFoundException("Reservation not found: " + reservationId));
        List<ReservationAllocation> allocations = reservationAllocationRepository
                .findAllByOrganizationIdAndReservationIdOrderByCreatedAtAsc(organizationId, reservationId);
        List<ReservationAllocationResponse> allocationResponses = allocations.stream()
                .map(ReservationAllocationResponse::fromDomain)
                .toList();
        return ReservationResponse.fromDomain(reservation, allocationResponses);
    }

    public ReservationResponse getReservationByOrderId(UUID organizationId, UUID orderId) {
        Reservation reservation = reservationRepository.findByOrganizationIdAndOrderId(organizationId, orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Reservation not found for order: " + orderId));
        List<ReservationAllocation> allocations = reservationAllocationRepository
                .findAllByOrganizationIdAndReservationIdOrderByCreatedAtAsc(organizationId, reservation.getId());
        List<ReservationAllocationResponse> allocationResponses = allocations.stream()
                .map(ReservationAllocationResponse::fromDomain)
                .toList();
        return ReservationResponse.fromDomain(reservation, allocationResponses);
    }

    /**
     * Executes atomic multi-warehouse inventory reservation and returns the idempotent HTTP outcome.
     */
    public IdempotentOutcome<ReservationResponse> createReservationOutcome(
            UUID organizationId,
            UUID actorUserId,
            UUID orderId,
            String idempotencyKey
    ) {
        if (orderId == null) {
            throw new InvalidOperationException("Order ID must not be null");
        }
        String validKey = IdempotencyService.validateMandatoryKey(idempotencyKey);

        return retryableTransactionExecutor.executeWithRetry(
                SCOPE_ORDER_RESERVATION,
                () -> idempotencyService.executeOutcome(
                        organizationId,
                        actorUserId,
                        SCOPE_ORDER_RESERVATION,
                        Map.of("orderId", orderId.toString()),
                        validKey,
                        new CreateReservationRequest(orderId),
                        ReservationResponse.class,
                        () -> executeReservationOutcome(organizationId, actorUserId, orderId)
                )
        );
    }

    public ReservationResponse createReservation(
            UUID organizationId,
            UUID actorUserId,
            UUID orderId,
            String idempotencyKey
    ) {
        return unwrapOrThrow(createReservationOutcome(organizationId, actorUserId, orderId, idempotencyKey));
    }

    private OperationOutcome<ReservationResponse> executeReservationOutcome(
            UUID organizationId,
            UUID actorUserId,
            UUID orderId
    ) {
        // 1. Lock order row FOR UPDATE and revalidate
        Optional<LockedOrderInfo> orderOpt = jdbcReservationOperations.lockOrder(organizationId, orderId);
        if (orderOpt.isEmpty()) {
            return OperationOutcome.rejected(
                    HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
                    "Order not found: " + orderId,
                    orderId, Collections.emptyMap()
            );
        }
        LockedOrderInfo order = orderOpt.get();

        if (order.status() != OrderStatus.PENDING) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT, "INVALID_ORDER_STATE",
                    "Order must be in PENDING status to reserve inventory, but is " + order.status(),
                    orderId, Map.of("currentStatus", order.status().name())
            );
        }

        List<LockedOrderItemAllocationRow> orderItems =
                jdbcReservationOperations.findOrderItemsForReservation(organizationId, orderId);
        if (orderItems.isEmpty()) {
            return OperationOutcome.rejected(
                    HttpStatus.BAD_REQUEST, "EMPTY_ORDER_ITEMS",
                    "Order has no line items to reserve",
                    orderId, Collections.emptyMap()
            );
        }

        // 2. Lock ACTIVE reservation row FOR UPDATE (released/expired historical reservations do not block re-reservation of PENDING orders)
        Optional<LockedReservationInfo> existingRes = jdbcReservationOperations.lockActiveReservationForOrder(organizationId, orderId);
        if (existingRes.isPresent()) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT, "INVALID_ORDER_STATE",
                    "Order already has a reservation with status: " + existingRes.get().status(),
                    existingRes.get().id(), Map.of("orderId", orderId)
            );
        }

        // 3. Lock warehouse rows using FOR SHARE, sorted by warehouse ID ascending
        List<LockedWarehouseInfo> allWarehouses = jdbcReservationOperations.lockAndGetWarehouses(organizationId);
        List<LockedWarehouseInfo> activeWarehouses = allWarehouses.stream()
                .filter(LockedWarehouseInfo::active)
                .toList();

        if (activeWarehouses.isEmpty()) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT, "INSUFFICIENT_STOCK",
                    "No active warehouses available for reservation",
                    orderId, Collections.emptyMap()
            );
        }

        // Business allocation priority: priority ASC, normalized_code ASC
        List<LockedWarehouseInfo> allocationWarehouses = new ArrayList<>(activeWarehouses);
        allocationWarehouses.sort(
                Comparator.comparingInt(LockedWarehouseInfo::priority)
                        .thenComparing(LockedWarehouseInfo::normalizedCode)
        );

        // 4. Lock product rows using FOR SHARE, sorted by product ID ascending
        List<UUID> distinctProductIds = orderItems.stream()
                .map(LockedOrderItemAllocationRow::productId)
                .distinct()
                .sorted()
                .toList();

        List<LockedProductInfo> lockedProducts = jdbcReservationOperations.lockAndGetProducts(organizationId, distinctProductIds);
        Map<UUID, LockedProductInfo> productMap = new HashMap<>();
        for (LockedProductInfo p : lockedProducts) {
            productMap.put(p.id(), p);
        }

        for (UUID pid : distinctProductIds) {
            LockedProductInfo p = productMap.get(pid);
            if (p == null) {
                return OperationOutcome.rejected(
                        HttpStatus.NOT_FOUND, "PRODUCT_NOT_FOUND",
                        "Product not found: " + pid,
                        pid, Collections.emptyMap()
                );
            }
            if (!p.active()) {
                return OperationOutcome.rejected(
                        HttpStatus.CONFLICT, "PRODUCT_INACTIVE",
                        "Product is inactive: " + p.sku(),
                        p.id(), Map.of("sku", p.sku())
                );
            }
        }

        // 5. Lock inventory balance rows using FOR UPDATE, sorted by product_id ASC, warehouse_id ASC
        List<InventoryBalance> lockedBalances = jdbcReservationOperations.lockAndGetExistingBalances(organizationId, distinctProductIds);
        Map<ProductWarehouseKey, InventoryBalance> balanceMap = new HashMap<>();
        for (InventoryBalance b : lockedBalances) {
            balanceMap.put(new ProductWarehouseKey(b.getProductId(), b.getWarehouseId()), b);
        }

        // Initialize shared mutable availability map across all warehouses and products
        Map<ProductWarehouseKey, BigDecimal> availableStock = new HashMap<>();
        for (UUID pid : distinctProductIds) {
            for (LockedWarehouseInfo wh : activeWarehouses) {
                ProductWarehouseKey key = new ProductWarehouseKey(pid, wh.id());
                InventoryBalance b = balanceMap.get(key);
                BigDecimal avail = BigDecimal.ZERO;
                if (b != null) {
                    BigDecimal diff = b.getOnHandDecimal().subtract(b.getReservedDecimal());
                    avail = diff.compareTo(BigDecimal.ZERO) > 0 ? NumericQuantityValidator.normalize(diff) : BigDecimal.ZERO;
                }
                availableStock.put(key, avail);
            }
        }

        // 6. Multi-warehouse deterministic allocation algorithm (BigDecimal)
        List<PlannedAllocation> plannedAllocations = new ArrayList<>();

        for (LockedOrderItemAllocationRow item : orderItems) {
            UUID orderItemId = item.id();
            UUID productId = item.productId();
            BigDecimal requestedQty = NumericQuantityValidator.normalize(item.quantity());

            // Preference: single warehouse that can fulfill the entire line
            LockedWarehouseInfo singleWh = null;
            for (LockedWarehouseInfo wh : allocationWarehouses) {
                ProductWarehouseKey key = new ProductWarehouseKey(productId, wh.id());
                BigDecimal currentAvail = availableStock.getOrDefault(key, BigDecimal.ZERO);
                if (currentAvail.compareTo(requestedQty) >= 0) {
                    singleWh = wh;
                    break;
                }
            }

            if (singleWh != null) {
                ProductWarehouseKey key = new ProductWarehouseKey(productId, singleWh.id());
                BigDecimal currentAvail = availableStock.get(key);
                availableStock.put(key, NumericQuantityValidator.normalize(currentAvail.subtract(requestedQty)));
                plannedAllocations.add(new PlannedAllocation(orderItemId, productId, singleWh.id(), requestedQty));
            } else {
                // Split line across eligible warehouses in priority order
                BigDecimal remainingNeeded = requestedQty;
                for (LockedWarehouseInfo wh : allocationWarehouses) {
                    if (remainingNeeded.compareTo(BigDecimal.ZERO) == 0) {
                        break;
                    }
                    ProductWarehouseKey key = new ProductWarehouseKey(productId, wh.id());
                    BigDecimal currentAvail = availableStock.getOrDefault(key, BigDecimal.ZERO);
                    if (currentAvail.compareTo(BigDecimal.ZERO) > 0) {
                        BigDecimal allocQty = remainingNeeded.min(currentAvail);
                        availableStock.put(key, NumericQuantityValidator.normalize(currentAvail.subtract(allocQty)));
                        remainingNeeded = NumericQuantityValidator.normalize(remainingNeeded.subtract(allocQty));
                        plannedAllocations.add(new PlannedAllocation(orderItemId, productId, wh.id(), allocQty));
                    }
                }

                if (remainingNeeded.compareTo(BigDecimal.ZERO) > 0) {
                    return OperationOutcome.rejected(
                            HttpStatus.CONFLICT, "INSUFFICIENT_STOCK",
                            "Insufficient stock to reserve order item " + item.id()
                                    + " (SKU: " + item.skuSnapshot() + "). Requested: "
                                    + NumericQuantityValidator.toPlainString(requestedQty)
                                    + ", unfulfilled: " + NumericQuantityValidator.toPlainString(remainingNeeded),
                            productId, Map.of("orderItemId", item.id(), "sku", item.skuSnapshot())
                    );
                }
            }
        }

        // Verify total allocated for each line equals requested
        for (LockedOrderItemAllocationRow item : orderItems) {
            BigDecimal totalAlloc = plannedAllocations.stream()
                    .filter(a -> a.orderItemId().equals(item.id()))
                    .map(PlannedAllocation::quantity)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (totalAlloc.compareTo(item.quantity()) != 0) {
                throw new IllegalStateException("Allocation quantity mismatch for order item " + item.id()
                        + ": requested=" + NumericQuantityValidator.toPlainString(item.quantity())
                        + ", allocated=" + NumericQuantityValidator.toPlainString(totalAlloc));
            }
        }

        // 7. Atomic database operations
        UUID reservationId = UUID.randomUUID();

        InsertedReservationHeader header = jdbcReservationOperations.insertReservation(
                reservationId, organizationId, orderId, defaultTtlMinutes
        );
        Instant dbCreatedAt = header.createdAt();
        Instant dbExpiresAt = header.expiresAt();

        List<ReservationAllocationResponse> allocationResponses = new ArrayList<>(plannedAllocations.size());
        for (PlannedAllocation a : plannedAllocations) {
            UUID allocId = UUID.randomUUID();
            jdbcReservationOperations.insertReservationAllocation(
                    allocId, organizationId, reservationId, orderId, a.orderItemId(), a.productId(), a.warehouseId(), a.quantity()
            );
            allocationResponses.add(new ReservationAllocationResponse(
                    allocId, a.orderItemId(), a.productId(), a.warehouseId(), a.quantity(), dbCreatedAt
            ));
        }

        UUID txId = UUID.randomUUID();
        jdbcReservationOperations.insertInventoryTransaction(
                txId, organizationId, "RESERVATION", "ORDER", orderId, "Inventory hold for order " + orderId, actorUserId
        );

        Map<ProductWarehouseKey, BigDecimal> totalReservedByPw = new LinkedHashMap<>();
        for (PlannedAllocation a : plannedAllocations) {
            ProductWarehouseKey key = new ProductWarehouseKey(a.productId(), a.warehouseId());
            totalReservedByPw.merge(key, a.quantity(), BigDecimal::add);
        }

        List<ProductWarehouseKey> sortedKeys = new ArrayList<>(totalReservedByPw.keySet());
        Collections.sort(sortedKeys);

        int entryNumber = 1;
        for (ProductWarehouseKey key : sortedKeys) {
            BigDecimal reservedDelta = NumericQuantityValidator.normalize(totalReservedByPw.get(key));
            InventoryBalance balance = balanceMap.get(key);
            if (balance == null) {
                throw new IllegalStateException("Unexpected missing balance for allocated product " + key.productId());
            }

            jdbcReservationOperations.updateInventoryBalanceReserved(balance.getId(), organizationId, reservedDelta);
            jdbcReservationOperations.insertInventoryLedgerEntry(
                    UUID.randomUUID(), organizationId, txId, entryNumber++, key.productId(), key.warehouseId(),
                    BigDecimal.ZERO, reservedDelta
            );
        }

        BigDecimal totalReservedQty = plannedAllocations.stream()
                .map(PlannedAllocation::quantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        auditLogService.logReservationCreated(
                organizationId,
                actorUserId,
                reservationId,
                orderId,
                plannedAllocations.size(),
                totalReservedQty,
                dbExpiresAt,
                txId
        );

        ReservationResponse response = new ReservationResponse(
                reservationId,
                organizationId,
                orderId,
                ReservationStatus.ACTIVE,
                dbExpiresAt,
                allocationResponses,
                dbCreatedAt,
                header.updatedAt()
        );
        return OperationOutcome.ok(response, reservationId);
    }

    /**
     * Releases an ACTIVE reservation by reservation ID without modifying order status (order remains PENDING
     * so it can be re-reserved). Rejects CONFIRMED/FULFILLED/CANCELLED/EXPIRED orders cleanly.
     */
    public IdempotentOutcome<ReservationResponse> releaseReservationOutcome(
            UUID organizationId,
            UUID actorUserId,
            UUID reservationId,
            String idempotencyKey
    ) {
        if (reservationId == null) {
            throw new InvalidOperationException("Reservation ID must not be null");
        }
        String validKey = IdempotencyService.validateMandatoryKey(idempotencyKey);

        return retryableTransactionExecutor.executeWithRetry(
                SCOPE_RESERVATION_RELEASE,
                () -> idempotencyService.executeOutcome(
                        organizationId,
                        actorUserId,
                        SCOPE_RESERVATION_RELEASE,
                        Map.of("reservationId", reservationId.toString()),
                        validKey,
                        Map.of("reservationId", reservationId.toString()),
                        ReservationResponse.class,
                        () -> executeReleaseByReservationIdOutcome(organizationId, actorUserId, reservationId)
                )
        );
    }

    public ReservationResponse releaseReservation(
            UUID organizationId,
            UUID actorUserId,
            UUID reservationId,
            String idempotencyKey
    ) {
        return unwrapOrThrow(releaseReservationOutcome(organizationId, actorUserId, reservationId, idempotencyKey));
    }

    /**
     * Releases an ACTIVE reservation for an order ID without modifying order status (order remains PENDING
     * so it can be re-reserved).
     */
    public IdempotentOutcome<ReservationResponse> releaseReservationForOrderOutcome(
            UUID organizationId,
            UUID actorUserId,
            UUID orderId,
            String idempotencyKey
    ) {
        if (orderId == null) {
            throw new InvalidOperationException("Order ID must not be null");
        }
        String validKey = IdempotencyService.validateMandatoryKey(idempotencyKey);

        return retryableTransactionExecutor.executeWithRetry(
                SCOPE_RESERVATION_RELEASE,
                () -> idempotencyService.executeOutcome(
                        organizationId,
                        actorUserId,
                        SCOPE_RESERVATION_RELEASE,
                        Map.of("orderId", orderId.toString()),
                        validKey,
                        Map.of("orderId", orderId.toString()),
                        ReservationResponse.class,
                        () -> executeReleaseUnderOrderOutcome(organizationId, actorUserId, orderId, null)
                )
        );
    }

    public ReservationResponse releaseReservationForOrder(
            UUID organizationId,
            UUID actorUserId,
            UUID orderId,
            String idempotencyKey
    ) {
        return unwrapOrThrow(releaseReservationForOrderOutcome(organizationId, actorUserId, orderId, idempotencyKey));
    }

    private OperationOutcome<ReservationResponse> executeReleaseByReservationIdOutcome(
            UUID organizationId,
            UUID actorUserId,
            UUID reservationId
    ) {
        // Read order_id without locking first so canonical Order -> Reservation lock order is preserved
        Optional<UUID> orderIdOpt = jdbcReservationOperations.findOrderIdByReservationId(organizationId, reservationId);
        if (orderIdOpt.isEmpty()) {
            return OperationOutcome.rejected(
                    HttpStatus.NOT_FOUND, "RESERVATION_NOT_FOUND",
                    "Reservation not found: " + reservationId,
                    reservationId, Collections.emptyMap()
            );
        }
        return executeReleaseUnderOrderOutcome(organizationId, actorUserId, orderIdOpt.get(), reservationId);
    }

    private OperationOutcome<ReservationResponse> executeReleaseUnderOrderOutcome(
            UUID organizationId,
            UUID actorUserId,
            UUID orderId,
            UUID expectedReservationId
    ) {
        // 1. Lock order FOR UPDATE (Tier 1)
        Optional<LockedOrderInfo> orderOpt = jdbcReservationOperations.lockOrder(organizationId, orderId);
        if (orderOpt.isEmpty()) {
            return OperationOutcome.rejected(
                    HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
                    "Order not found: " + orderId,
                    orderId, Collections.emptyMap()
            );
        }
        LockedOrderInfo order = orderOpt.get();

        // 2. Lock reservation FOR UPDATE (Tier 2)
        UUID targetReservationId;
        String currentResStatus;
        if (expectedReservationId != null) {
            Optional<LockedReservationByIdInfo> resOpt = jdbcReservationOperations.lockReservationById(organizationId, expectedReservationId);
            if (resOpt.isEmpty()) {
                return OperationOutcome.rejected(
                        HttpStatus.NOT_FOUND, "RESERVATION_NOT_FOUND",
                        "Reservation not found: " + expectedReservationId,
                        expectedReservationId, Collections.emptyMap()
                );
            }
            targetReservationId = resOpt.get().id();
            currentResStatus = resOpt.get().status();
        } else {
            Optional<LockedReservationInfo> resOpt = jdbcReservationOperations.lockActiveReservationForOrder(organizationId, orderId);
            if (resOpt.isEmpty()) {
                if (order.status() != OrderStatus.PENDING) {
                    return OperationOutcome.rejected(
                            HttpStatus.CONFLICT, "INVALID_ORDER_STATE",
                            "Reservations cannot be released when order is in status: " + order.status(),
                            orderId, Map.of("currentStatus", order.status().name())
                    );
                }
                return OperationOutcome.rejected(
                        HttpStatus.CONFLICT, "INVALID_RESERVATION_STATE",
                        "Order has no ACTIVE reservation to release: " + orderId,
                        orderId, Collections.emptyMap()
                );
            }
            targetReservationId = resOpt.get().id();
            currentResStatus = resOpt.get().status();
        }

        if (order.status() != OrderStatus.PENDING) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT, "INVALID_ORDER_STATE",
                    "Only PENDING orders may release reservations directly, but order status is: " + order.status(),
                    orderId, Map.of("currentStatus", order.status().name())
            );
        }

        if (!"ACTIVE".equals(currentResStatus)) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT, "INVALID_RESERVATION_STATE",
                    "Reservation must be ACTIVE to release, but was: " + currentResStatus,
                    targetReservationId, Map.of("currentStatus", currentResStatus)
            );
        }

        // 3. Retrieve allocations and lock balances in canonical order
        List<LockedAllocationInfo> allocations =
                jdbcReservationOperations.getReservationAllocations(organizationId, targetReservationId);

        UUID releaseTxId = null;
        if (!allocations.isEmpty()) {
            Map<ProductWarehouseKey, BigDecimal> totalReservedByPw = new LinkedHashMap<>();
            Set<UUID> distinctProductIds = new TreeSet<>();
            for (LockedAllocationInfo a : allocations) {
                ProductWarehouseKey key = new ProductWarehouseKey(a.productId(), a.warehouseId());
                totalReservedByPw.merge(key, NumericQuantityValidator.normalize(a.quantity()), BigDecimal::add);
                distinctProductIds.add(a.productId());
            }

            List<InventoryBalance> lockedBalances = jdbcReservationOperations.lockAndGetExistingBalances(
                    organizationId, new ArrayList<>(distinctProductIds)
            );
            Map<ProductWarehouseKey, InventoryBalance> balanceMap = new HashMap<>();
            for (InventoryBalance b : lockedBalances) {
                balanceMap.put(new ProductWarehouseKey(b.getProductId(), b.getWarehouseId()), b);
            }

            for (Map.Entry<ProductWarehouseKey, BigDecimal> entry : totalReservedByPw.entrySet()) {
                ProductWarehouseKey key = entry.getKey();
                BigDecimal releaseQty = entry.getValue();
                InventoryBalance balance = balanceMap.get(key);
                if (balance == null) {
                    throw new IllegalStateException("Missing inventory balance for allocated product " + key.productId());
                }
                if (balance.getReservedDecimal().compareTo(releaseQty) < 0) {
                    throw new IllegalStateException("Reserved balance for product " + key.productId()
                            + " in warehouse " + key.warehouseId() + " (" + balance.getReservedDecimal()
                            + ") is less than release quantity: " + releaseQty);
                }
            }

            UUID txId = UUID.randomUUID();
            releaseTxId = txId;
            jdbcReservationOperations.insertInventoryTransaction(
                    txId, organizationId, "RELEASE", "ORDER", orderId,
                    "Manual release for reservation " + targetReservationId, actorUserId
            );

            List<ProductWarehouseKey> sortedKeys = new ArrayList<>(totalReservedByPw.keySet());
            Collections.sort(sortedKeys);

            int entryNumber = 1;
            for (ProductWarehouseKey key : sortedKeys) {
                BigDecimal releaseQty = NumericQuantityValidator.normalize(totalReservedByPw.get(key));
                InventoryBalance balance = balanceMap.get(key);
                jdbcReservationOperations.updateInventoryBalanceRelease(balance.getId(), organizationId, releaseQty);
                jdbcReservationOperations.insertInventoryLedgerEntry(
                        UUID.randomUUID(), organizationId, txId, entryNumber++, key.productId(), key.warehouseId(),
                        BigDecimal.ZERO, releaseQty.negate()
                );
            }
        }

        // 4. Mark reservation RELEASED while preserving Order PENDING status
        jdbcReservationOperations.updateReservationStatus(organizationId, targetReservationId, ReservationStatus.RELEASED);

        auditLogService.logReservationReleased(
                organizationId,
                actorUserId,
                targetReservationId,
                orderId,
                "Manual reservation release",
                releaseTxId
        );

        ReservationResponse released = jdbcReservationOperations.findReservationSummary(organizationId, targetReservationId)
                .orElseThrow(() -> new ResourceNotFoundException("Reservation not found after release: " + targetReservationId));
        return OperationOutcome.ok(released, targetReservationId);
    }

    private static ReservationResponse unwrapOrThrow(IdempotentOutcome<ReservationResponse> outcome) {
        if (!outcome.isRejected()) {
            return outcome.body();
        }
        Map<String, Object> errorBody = outcome.errorBody() != null ? outcome.errorBody() : Collections.emptyMap();
        String code = Objects.toString(errorBody.get("code"), "INVALID_OPERATION");
        String message = Objects.toString(errorBody.get("message"), "Reservation operation rejected");

        if (outcome.statusCode() == HttpStatus.NOT_FOUND.value()) {
            throw new ResourceNotFoundException(message);
        }
        if ("INVALID_ORDER_STATE".equals(code)) {
            throw new InvalidOrderStateException(message);
        }
        if ("INSUFFICIENT_STOCK".equals(code)) {
            throw new InsufficientStockException(message);
        }
        throw new InvalidOperationException(message);
    }

    private record PlannedAllocation(
            UUID orderItemId,
            UUID productId,
            UUID warehouseId,
            BigDecimal quantity
    ) {}
}
