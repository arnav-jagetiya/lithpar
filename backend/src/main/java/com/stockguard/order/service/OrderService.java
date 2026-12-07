package com.stockguard.order.service;

import com.stockguard.audit.service.AuditLogService;
import com.stockguard.inventory.domain.InventoryBalance;
import com.stockguard.inventory.repository.JdbcInventoryOperations.ProductWarehouseKey;
import com.stockguard.order.domain.MonetaryValidator;
import com.stockguard.order.domain.Order;
import com.stockguard.order.domain.OrderItem;
import com.stockguard.order.domain.OrderStatus;
import com.stockguard.order.dto.CreateOrderRequest;
import com.stockguard.order.dto.OrderDetailResponse;
import com.stockguard.order.dto.OrderItemRequest;
import com.stockguard.order.dto.OrderItemResponse;
import com.stockguard.order.dto.OrderLifecycleActionRequest;
import com.stockguard.order.dto.OrderResponse;
import com.stockguard.order.exception.InvalidOrderStateException;
import com.stockguard.order.repository.JdbcOrderOperations;
import com.stockguard.order.repository.OrderItemRepository;
import com.stockguard.order.repository.OrderRepository;
import com.stockguard.reservation.domain.ReservationStatus;
import com.stockguard.reservation.repository.JdbcReservationOperations;
import com.stockguard.reservation.repository.JdbcReservationOperations.LockedAllocationInfo;
import com.stockguard.reservation.repository.JdbcReservationOperations.LockedOrderInfo;
import com.stockguard.reservation.repository.JdbcReservationOperations.LockedReservationInfo;
import com.stockguard.shared.exception.DuplicateResourceException;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.*;

/**
 * Service managing customer order creation, line item persistence with immutable snapshots
 * (including unit of measure), order lifecycle transitions (confirmation, cancellation,
 * fulfillment), and retrieval within tenant organization boundaries.
 */
@Service
public class OrderService {

    public static final String SCOPE_ORDER_CREATE = "ORDER_CREATE";
    public static final String SCOPE_ORDER_CONFIRM = "ORDER_CONFIRMATION";
    public static final String SCOPE_ORDER_CANCEL = "ORDER_CANCELLATION";
    public static final String SCOPE_ORDER_FULFILL = "ORDER_FULFILLMENT";

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final JdbcOrderOperations jdbcOrderOperations;
    private final JdbcReservationOperations jdbcReservationOperations;
    private final IdempotencyService idempotencyService;
    private final RetryableTransactionExecutor retryableTransactionExecutor;
    private final AuditLogService auditLogService;

    @Autowired
    public OrderService(
            OrderRepository orderRepository,
            OrderItemRepository orderItemRepository,
            JdbcOrderOperations jdbcOrderOperations,
            JdbcReservationOperations jdbcReservationOperations,
            IdempotencyService idempotencyService,
            RetryableTransactionExecutor retryableTransactionExecutor,
            AuditLogService auditLogService
    ) {
        this.orderRepository = Objects.requireNonNull(orderRepository, "orderRepository must not be null");
        this.orderItemRepository = Objects.requireNonNull(orderItemRepository, "orderItemRepository must not be null");
        this.jdbcOrderOperations = Objects.requireNonNull(jdbcOrderOperations, "jdbcOrderOperations must not be null");
        this.jdbcReservationOperations = jdbcReservationOperations;
        this.idempotencyService = Objects.requireNonNull(idempotencyService, "idempotencyService must not be null");
        this.retryableTransactionExecutor = Objects.requireNonNull(retryableTransactionExecutor, "retryableTransactionExecutor must not be null");
        this.auditLogService = Objects.requireNonNull(auditLogService, "auditLogService must not be null");
    }

    public OrderService(
            OrderRepository orderRepository,
            OrderItemRepository orderItemRepository,
            JdbcOrderOperations jdbcOrderOperations,
            JdbcReservationOperations jdbcReservationOperations,
            IdempotencyService idempotencyService,
            PlatformTransactionManager transactionManager,
            AuditLogService auditLogService
    ) {
        this(
                orderRepository,
                orderItemRepository,
                jdbcOrderOperations,
                jdbcReservationOperations,
                idempotencyService,
                new RetryableTransactionExecutor(Objects.requireNonNull(transactionManager, "transactionManager must not be null")),
                auditLogService
        );
    }

    public OrderService(
            OrderRepository orderRepository,
            OrderItemRepository orderItemRepository,
            JdbcOrderOperations jdbcOrderOperations,
            IdempotencyService idempotencyService,
            PlatformTransactionManager transactionManager,
            AuditLogService auditLogService
    ) {
        this(
                orderRepository,
                orderItemRepository,
                jdbcOrderOperations,
                null,
                idempotencyService,
                new RetryableTransactionExecutor(Objects.requireNonNull(transactionManager, "transactionManager must not be null")),
                auditLogService
        );
    }

    /**
     * Creates a new customer order with line items in PENDING status and returns the idempotent HTTP outcome.
     */
    public IdempotentOutcome<OrderResponse> createOrderOutcome(
            UUID organizationId,
            UUID actorUserId,
            CreateOrderRequest request,
            String idempotencyKey
    ) {
        validateCreateOrderRequest(request);
        String validKey = IdempotencyService.validateMandatoryKey(idempotencyKey);

        return retryableTransactionExecutor.executeWithRetry(
                SCOPE_ORDER_CREATE,
                () -> idempotencyService.executeOutcome(
                        organizationId,
                        actorUserId,
                        SCOPE_ORDER_CREATE,
                        Collections.emptyMap(),
                        validKey,
                        request,
                        OrderResponse.class,
                        () -> executeOrderCreationOutcome(organizationId, actorUserId, request)
                )
        );
    }

    public OrderResponse createOrder(
            UUID organizationId,
            UUID actorUserId,
            CreateOrderRequest request,
            String idempotencyKey
    ) {
        return unwrapOrThrow(createOrderOutcome(organizationId, actorUserId, request, idempotencyKey));
    }

    private OperationOutcome<OrderResponse> executeOrderCreationOutcome(
            UUID organizationId,
            UUID actorUserId,
            CreateOrderRequest request
    ) {
        List<UUID> productIds = request.items().stream()
                .map(OrderItemRequest::productId)
                .toList();

        // 1. Lock referenced products in canonical ascending ID order under FOR SHARE
        List<JdbcOrderOperations.LockedProductSnapshot> snapshots =
                jdbcOrderOperations.lockAndGetProductsForSnapshot(organizationId, productIds);

        Map<UUID, JdbcOrderOperations.LockedProductSnapshot> snapshotMap = new HashMap<>();
        for (JdbcOrderOperations.LockedProductSnapshot p : snapshots) {
            snapshotMap.put(p.id(), p);
        }

        // 2. Validate product existence, active status, fractional quantity policy, and compute authoritative total
        List<BigDecimal> validatedQuantities = new ArrayList<>(request.items().size());
        List<BigDecimal> validatedPrices = new ArrayList<>(request.items().size());
        BigDecimal totalAmount = BigDecimal.ZERO;

        for (OrderItemRequest item : request.items()) {
            JdbcOrderOperations.LockedProductSnapshot p = snapshotMap.get(item.productId());
            if (p == null) {
                return OperationOutcome.rejected(
                        HttpStatus.NOT_FOUND, "PRODUCT_NOT_FOUND",
                        "Product not found: " + item.productId(),
                        item.productId(), Collections.emptyMap()
                );
            }
            if (!p.active()) {
                return OperationOutcome.rejected(
                        HttpStatus.CONFLICT, "PRODUCT_INACTIVE",
                        "Product is inactive: " + p.sku(),
                        p.id(), Map.of("sku", p.sku())
                );
            }

            BigDecimal validatedQty;
            try {
                validatedQty = NumericQuantityValidator.validatePositive(
                        item.quantity(), "quantity", p.allowFractional()
                );
            } catch (InvalidOperationException ex) {
                return OperationOutcome.rejected(
                        HttpStatus.BAD_REQUEST, "INVALID_QUANTITY",
                        ex.getMessage(),
                        p.id(), Map.of("allowFractional", p.allowFractional())
                );
            }

            BigDecimal validatedPrice = MonetaryValidator.validate(item.unitPrice(), "unitPrice");
            BigDecimal lineTotal = validatedPrice.multiply(validatedQty)
                    .setScale(MonetaryValidator.MAX_SCALE, RoundingMode.HALF_UP);
            totalAmount = totalAmount.add(lineTotal);

            validatedQuantities.add(validatedQty);
            validatedPrices.add(validatedPrice);
        }

        final BigDecimal validatedTotal;
        try {
            validatedTotal = MonetaryValidator.validate(totalAmount, "totalAmount");
        } catch (InvalidOperationException ex) {
            return OperationOutcome.rejected(
                    HttpStatus.BAD_REQUEST, "INVALID_ORDER_TOTAL",
                    ex.getMessage(),
                    null, Collections.emptyMap()
            );
        }

        String currency = (request.currency() != null && !request.currency().isBlank())
                ? request.currency().trim().toUpperCase(Locale.ROOT)
                : jdbcOrderOperations.getOrganizationDefaultCurrency(organizationId);

        String externalRef = (request.externalOrderReference() != null && !request.externalOrderReference().isBlank())
                ? request.externalOrderReference().trim()
                : null;

        if (externalRef != null && jdbcOrderOperations.existsActiveOrderByExternalReference(organizationId, externalRef)) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT, "DUPLICATE_EXTERNAL_ORDER_REFERENCE",
                    "An active order with external reference already exists: " + externalRef,
                    null, Map.of("externalOrderReference", externalRef)
            );
        }

        // 3. Collision-safe conflict-aware order number insertion inside the same transaction
        UUID orderId = UUID.randomUUID();
        String finalOrderNumber = null;
        int maxAttempts = 3;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            String candidateOrderNumber = jdbcOrderOperations.generateOrderNumber();
            Optional<UUID> insertedId = jdbcOrderOperations.tryInsertOrder(
                    orderId,
                    organizationId,
                    candidateOrderNumber,
                    request.customerReference(),
                    externalRef,
                    currency,
                    validatedTotal,
                    actorUserId
            );

            if (insertedId.isPresent()) {
                finalOrderNumber = candidateOrderNumber;
                break;
            }

            // Re-check whether ON CONFLICT DO NOTHING fired due to concurrent active external reference
            if (externalRef != null && jdbcOrderOperations.existsActiveOrderByExternalReference(organizationId, externalRef)) {
                return OperationOutcome.rejected(
                        HttpStatus.CONFLICT, "DUPLICATE_EXTERNAL_ORDER_REFERENCE",
                        "An active order with external reference already exists: " + externalRef,
                        null, Map.of("externalOrderReference", externalRef)
                );
            }

            log.warn("Order number collision on {} (attempt {}/{}). Retrying...", candidateOrderNumber, attempt, maxAttempts);
        }

        if (finalOrderNumber == null) {
            throw new IllegalStateException("Failed to generate unique order number after " + maxAttempts + " attempts");
        }

        // 4. Insert order items with immutable snapshots (including base_uom) inside the same transaction
        for (int i = 0; i < request.items().size(); i++) {
            OrderItemRequest item = request.items().get(i);
            JdbcOrderOperations.LockedProductSnapshot p = snapshotMap.get(item.productId());
            String uomSnapshot = (p.baseUom() != null && !p.baseUom().isBlank()) ? p.baseUom() : "UNIT";
            jdbcOrderOperations.insertOrderItem(
                    UUID.randomUUID(),
                    organizationId,
                    orderId,
                    i + 1,
                    item.productId(),
                    p.sku(),
                    p.name(),
                    uomSnapshot,
                    validatedQuantities.get(i),
                    validatedPrices.get(i)
            );
        }

        auditLogService.logOrderCreated(
                organizationId,
                actorUserId,
                orderId,
                finalOrderNumber,
                currency,
                validatedTotal,
                request.items().size(),
                request.customerReference(),
                externalRef
        );

        final String createdOrderNumber = finalOrderNumber;
        OrderResponse created = jdbcOrderOperations.findOrderSummary(organizationId, orderId)
                .orElseGet(() -> {
                    Instant now = Instant.now();
                    return new OrderResponse(
                            orderId,
                            organizationId,
                            createdOrderNumber,
                            request.customerReference(),
                            externalRef,
                            OrderStatus.PENDING,
                            currency,
                            validatedTotal,
                            request.items().size(),
                            now,
                            now
                    );
                });

        return OperationOutcome.created(created, orderId);
    }

    @Transactional(readOnly = true)
    public OrderDetailResponse getOrder(UUID organizationId, UUID orderId) {
        Order order = orderRepository.findByIdAndOrganizationId(orderId, organizationId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));

        List<OrderItem> items = orderItemRepository.findAllByOrganizationIdAndOrderIdOrderByLineNumberAsc(organizationId, orderId);
        List<OrderItemResponse> itemResponses = items.stream()
                .map(OrderItemResponse::fromDomain)
                .toList();

        return OrderDetailResponse.fromDomain(order, itemResponses);
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> listOrders(UUID organizationId, OrderStatus status, int limit) {
        if (status == OrderStatus.FULFILLING) {
            throw new InvalidOperationException("Order status FULFILLING is deprecated and unsupported for filtering");
        }
        int boundedLimit = Math.max(1, Math.min(limit, 200));
        List<Order> orders = orderRepository.listOrders(
                organizationId,
                status,
                PageRequest.of(0, boundedLimit)
        );
        if (orders.isEmpty()) {
            return List.of();
        }

        List<UUID> orderIds = orders.stream().map(Order::getId).toList();
        Map<UUID, Integer> itemCountsByOrderId = new HashMap<>();
        for (Object[] row : orderItemRepository.countItemsByOrganizationIdAndOrderIds(organizationId, orderIds)) {
            itemCountsByOrderId.put((UUID) row[0], ((Number) row[1]).intValue());
        }

        return orders.stream()
                .map(o -> OrderResponse.fromDomain(o, itemCountsByOrderId.getOrDefault(o.getId(), 0)))
                .toList();
    }

    private void validateCreateOrderRequest(CreateOrderRequest request) {
        if (request == null) {
            throw new InvalidOperationException("Create order request must not be null");
        }
        if (request.items() == null || request.items().isEmpty()) {
            throw new InvalidOperationException("Order must contain at least one item line");
        }
        for (OrderItemRequest item : request.items()) {
            if (item.productId() == null) {
                throw new InvalidOperationException("Product ID must not be null");
            }
            // Syntactic bounds/scale check; product allowFractional policy checked under FOR SHARE inside TX
            NumericQuantityValidator.validatePositive(item.quantity(), "quantity", true);
            MonetaryValidator.validate(item.unitPrice(), "unitPrice");
        }
    }

    /**
     * Confirms an order (PENDING -> CONFIRMED) and returns the idempotent HTTP outcome.
     */
    public IdempotentOutcome<OrderResponse> confirmOrderOutcome(
            UUID organizationId,
            UUID actorUserId,
            UUID orderId,
            String idempotencyKey
    ) {
        if (orderId == null) {
            throw new InvalidOperationException("Order ID must not be null");
        }
        ensureReservationOperationsAvailable();
        String validKey = IdempotencyService.validateMandatoryKey(idempotencyKey);

        return retryableTransactionExecutor.executeWithRetry(
                SCOPE_ORDER_CONFIRM,
                () -> idempotencyService.executeOutcome(
                        organizationId,
                        actorUserId,
                        SCOPE_ORDER_CONFIRM,
                        Map.of("orderId", orderId.toString()),
                        validKey,
                        new OrderLifecycleActionRequest(orderId),
                        OrderResponse.class,
                        () -> executeConfirmOrderOutcome(organizationId, actorUserId, orderId)
                )
        );
    }

    public OrderResponse confirmOrder(
            UUID organizationId,
            UUID actorUserId,
            UUID orderId,
            String idempotencyKey
    ) {
        return unwrapOrThrow(confirmOrderOutcome(organizationId, actorUserId, orderId, idempotencyKey));
    }

    private OperationOutcome<OrderResponse> executeConfirmOrderOutcome(
            UUID organizationId,
            UUID actorUserId,
            UUID orderId
    ) {
        // 1. Lock order FOR UPDATE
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
                    "Order must be in PENDING status to confirm, but was: " + order.status(),
                    orderId, Map.of("currentStatus", order.status().name())
            );
        }

        // 2. Lock ACTIVE reservation FOR UPDATE
        Optional<LockedReservationInfo> resOpt = jdbcReservationOperations.lockActiveReservationForOrder(organizationId, orderId);
        if (resOpt.isEmpty()) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT, "INVALID_ORDER_STATE",
                    "Order cannot be confirmed without an ACTIVE reservation",
                    orderId, Collections.emptyMap()
            );
        }
        LockedReservationInfo reservation = resOpt.get();

        // 3. Clear reservation expires_at (making it non-expiring)
        jdbcReservationOperations.clearReservationExpiresAt(organizationId, reservation.id());

        // 4. Update order status to CONFIRMED
        jdbcOrderOperations.updateOrderStatus(organizationId, orderId, OrderStatus.CONFIRMED);

        OrderResponse updated = jdbcOrderOperations.findOrderSummary(organizationId, orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));

        auditLogService.logOrderConfirmed(
                organizationId,
                actorUserId,
                orderId,
                updated.orderNumber(),
                reservation.id()
        );

        return OperationOutcome.ok(updated, orderId);
    }

    /**
     * Cancels an order (PENDING or CONFIRMED -> CANCELLED) and returns the idempotent HTTP outcome.
     */
    public IdempotentOutcome<OrderResponse> cancelOrderOutcome(
            UUID organizationId,
            UUID actorUserId,
            UUID orderId,
            String idempotencyKey
    ) {
        if (orderId == null) {
            throw new InvalidOperationException("Order ID must not be null");
        }
        ensureReservationOperationsAvailable();
        String validKey = IdempotencyService.validateMandatoryKey(idempotencyKey);

        return retryableTransactionExecutor.executeWithRetry(
                SCOPE_ORDER_CANCEL,
                () -> idempotencyService.executeOutcome(
                        organizationId,
                        actorUserId,
                        SCOPE_ORDER_CANCEL,
                        Map.of("orderId", orderId.toString()),
                        validKey,
                        new OrderLifecycleActionRequest(orderId),
                        OrderResponse.class,
                        () -> executeCancelOrderOutcome(organizationId, actorUserId, orderId)
                )
        );
    }

    public OrderResponse cancelOrder(
            UUID organizationId,
            UUID actorUserId,
            UUID orderId,
            String idempotencyKey
    ) {
        return unwrapOrThrow(cancelOrderOutcome(organizationId, actorUserId, orderId, idempotencyKey));
    }

    private OperationOutcome<OrderResponse> executeCancelOrderOutcome(
            UUID organizationId,
            UUID actorUserId,
            UUID orderId
    ) {
        // 1. Lock order FOR UPDATE
        Optional<LockedOrderInfo> orderOpt = jdbcReservationOperations.lockOrder(organizationId, orderId);
        if (orderOpt.isEmpty()) {
            return OperationOutcome.rejected(
                    HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
                    "Order not found: " + orderId,
                    orderId, Collections.emptyMap()
            );
        }
        LockedOrderInfo order = orderOpt.get();

        if (order.status() != OrderStatus.PENDING && order.status() != OrderStatus.CONFIRMED) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT, "INVALID_ORDER_STATE",
                    "Order in status " + order.status() + " cannot be cancelled",
                    orderId, Map.of("currentStatus", order.status().name())
            );
        }

        // 2. Lock ACTIVE reservation FOR UPDATE (if any)
        Optional<LockedReservationInfo> resOpt = jdbcReservationOperations.lockActiveReservationForOrder(organizationId, orderId);

        UUID releaseTxId = null;
        if (resOpt.isPresent()) {
            LockedReservationInfo res = resOpt.get();

            // 3. Retrieve allocations
            List<LockedAllocationInfo> allocations = jdbcReservationOperations.getReservationAllocations(organizationId, res.id());

            if (!allocations.isEmpty()) {
                Map<ProductWarehouseKey, BigDecimal> totalReservedByPw = new LinkedHashMap<>();
                Set<UUID> distinctProductIds = new TreeSet<>();
                for (LockedAllocationInfo a : allocations) {
                    ProductWarehouseKey key = new ProductWarehouseKey(a.productId(), a.warehouseId());
                    totalReservedByPw.merge(key, NumericQuantityValidator.normalize(a.quantity()), BigDecimal::add);
                    distinctProductIds.add(a.productId());
                }

                // Lock balances in canonical order: product_id ASC, warehouse_id ASC
                List<InventoryBalance> lockedBalances = jdbcReservationOperations.lockAndGetExistingBalances(
                        organizationId, new ArrayList<>(distinctProductIds)
                );
                Map<ProductWarehouseKey, InventoryBalance> balanceMap = new HashMap<>();
                for (InventoryBalance b : lockedBalances) {
                    balanceMap.put(new ProductWarehouseKey(b.getProductId(), b.getWarehouseId()), b);
                }

                UUID txId = UUID.randomUUID();
                releaseTxId = txId;
                jdbcReservationOperations.insertInventoryTransaction(
                        txId, organizationId, "RELEASE", "ORDER", orderId, "Order cancelled: " + orderId, actorUserId
                );

                List<ProductWarehouseKey> sortedKeys = new ArrayList<>(totalReservedByPw.keySet());
                Collections.sort(sortedKeys);

                int entryNumber = 1;
                for (ProductWarehouseKey key : sortedKeys) {
                    BigDecimal releaseQty = totalReservedByPw.get(key);
                    InventoryBalance balance = balanceMap.get(key);
                    if (balance == null) {
                        throw new IllegalStateException("Missing inventory balance for allocated product " + key.productId());
                    }

                    jdbcReservationOperations.updateInventoryBalanceRelease(balance.getId(), organizationId, releaseQty);
                    jdbcReservationOperations.insertInventoryLedgerEntry(
                            UUID.randomUUID(), organizationId, txId, entryNumber++, key.productId(), key.warehouseId(),
                            BigDecimal.ZERO, releaseQty.negate()
                    );
                }
            }

            // Mark reservation RELEASED
            jdbcReservationOperations.updateReservationStatus(organizationId, res.id(), ReservationStatus.RELEASED);
        } else if (order.status() == OrderStatus.CONFIRMED) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT, "INVALID_ORDER_STATE",
                    "Confirmed order missing reservation",
                    orderId, Collections.emptyMap()
            );
        }

        // Mark order CANCELLED
        jdbcOrderOperations.updateOrderStatus(organizationId, orderId, OrderStatus.CANCELLED);

        OrderResponse updated = jdbcOrderOperations.findOrderSummary(organizationId, orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));

        auditLogService.logOrderCancelled(
                organizationId,
                actorUserId,
                orderId,
                updated.orderNumber(),
                order.status().name(),
                "Order cancelled",
                resOpt.isPresent()
        );
        if (resOpt.isPresent()) {
            auditLogService.logReservationReleased(
                    organizationId,
                    actorUserId,
                    resOpt.get().id(),
                    orderId,
                    "Order cancelled",
                    releaseTxId
            );
        }

        return OperationOutcome.ok(updated, orderId);
    }

    /**
     * Fulfills an order (CONFIRMED -> FULFILLED) and returns the idempotent HTTP outcome.
     */
    public IdempotentOutcome<OrderResponse> fulfillOrderOutcome(
            UUID organizationId,
            UUID actorUserId,
            UUID orderId,
            String idempotencyKey
    ) {
        if (orderId == null) {
            throw new InvalidOperationException("Order ID must not be null");
        }
        ensureReservationOperationsAvailable();
        String validKey = IdempotencyService.validateMandatoryKey(idempotencyKey);

        return retryableTransactionExecutor.executeWithRetry(
                SCOPE_ORDER_FULFILL,
                () -> idempotencyService.executeOutcome(
                        organizationId,
                        actorUserId,
                        SCOPE_ORDER_FULFILL,
                        Map.of("orderId", orderId.toString()),
                        validKey,
                        new OrderLifecycleActionRequest(orderId),
                        OrderResponse.class,
                        () -> executeFulfillOrderOutcome(organizationId, actorUserId, orderId)
                )
        );
    }

    public OrderResponse fulfillOrder(
            UUID organizationId,
            UUID actorUserId,
            UUID orderId,
            String idempotencyKey
    ) {
        return unwrapOrThrow(fulfillOrderOutcome(organizationId, actorUserId, orderId, idempotencyKey));
    }

    private OperationOutcome<OrderResponse> executeFulfillOrderOutcome(
            UUID organizationId,
            UUID actorUserId,
            UUID orderId
    ) {
        // 1. Lock order FOR UPDATE
        Optional<LockedOrderInfo> orderOpt = jdbcReservationOperations.lockOrder(organizationId, orderId);
        if (orderOpt.isEmpty()) {
            return OperationOutcome.rejected(
                    HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
                    "Order not found: " + orderId,
                    orderId, Collections.emptyMap()
            );
        }
        LockedOrderInfo order = orderOpt.get();

        if (order.status() != OrderStatus.CONFIRMED) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT, "INVALID_ORDER_STATE",
                    "Order must be in CONFIRMED status to fulfill, but was: " + order.status(),
                    orderId, Map.of("currentStatus", order.status().name())
            );
        }

        // 2. Lock ACTIVE reservation FOR UPDATE
        Optional<LockedReservationInfo> resOpt = jdbcReservationOperations.lockActiveReservationForOrder(organizationId, orderId);
        if (resOpt.isEmpty()) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT, "INVALID_ORDER_STATE",
                    "Order cannot be fulfilled without an ACTIVE reservation",
                    orderId, Collections.emptyMap()
            );
        }
        LockedReservationInfo res = resOpt.get();

        // 3. Retrieve allocations
        List<LockedAllocationInfo> allocations = jdbcReservationOperations.getReservationAllocations(organizationId, res.id());
        if (allocations.isEmpty()) {
            return OperationOutcome.rejected(
                    HttpStatus.BAD_REQUEST, "EMPTY_RESERVATION_ALLOCATIONS",
                    "Active reservation has no allocations to fulfill",
                    orderId, Collections.emptyMap()
            );
        }

        Map<ProductWarehouseKey, BigDecimal> totalFulfillByPw = new LinkedHashMap<>();
        Set<UUID> distinctProductIds = new TreeSet<>();
        for (LockedAllocationInfo a : allocations) {
            ProductWarehouseKey key = new ProductWarehouseKey(a.productId(), a.warehouseId());
            totalFulfillByPw.merge(key, NumericQuantityValidator.normalize(a.quantity()), BigDecimal::add);
            distinctProductIds.add(a.productId());
        }

        // 4. Lock balances in canonical order: product_id ASC, warehouse_id ASC
        List<InventoryBalance> lockedBalances = jdbcReservationOperations.lockAndGetExistingBalances(
                organizationId, new ArrayList<>(distinctProductIds)
        );
        Map<ProductWarehouseKey, InventoryBalance> balanceMap = new HashMap<>();
        for (InventoryBalance b : lockedBalances) {
            balanceMap.put(new ProductWarehouseKey(b.getProductId(), b.getWarehouseId()), b);
        }

        // 5. Verify allocation / balance consistency
        for (Map.Entry<ProductWarehouseKey, BigDecimal> entry : totalFulfillByPw.entrySet()) {
            ProductWarehouseKey key = entry.getKey();
            BigDecimal needed = entry.getValue();
            InventoryBalance balance = balanceMap.get(key);
            if (balance == null) {
                throw new IllegalStateException("Missing inventory balance for allocated product " + key.productId());
            }
            if (balance.getOnHandDecimal().compareTo(needed) < 0 || balance.getReservedDecimal().compareTo(needed) < 0) {
                return OperationOutcome.rejected(
                        HttpStatus.CONFLICT, "INSUFFICIENT_STOCK",
                        "Inventory balance inconsistent for fulfillment of product " + key.productId()
                                + ": onHand=" + NumericQuantityValidator.toPlainString(balance.getOnHandDecimal())
                                + ", reserved=" + NumericQuantityValidator.toPlainString(balance.getReservedDecimal())
                                + ", needed=" + NumericQuantityValidator.toPlainString(needed),
                        orderId, Map.of("productId", key.productId(), "warehouseId", key.warehouseId())
                );
            }
        }

        // 6. Insert inventory transaction header
        UUID txId = UUID.randomUUID();
        jdbcReservationOperations.insertInventoryTransaction(
                txId, organizationId, "FULFILLMENT", "ORDER", orderId, "Order fulfillment for order " + orderId, actorUserId
        );

        // 7. Update balances and insert ledger entries in canonical order
        List<ProductWarehouseKey> sortedKeys = new ArrayList<>(totalFulfillByPw.keySet());
        Collections.sort(sortedKeys);

        int entryNumber = 1;
        for (ProductWarehouseKey key : sortedKeys) {
            BigDecimal fulfillQty = totalFulfillByPw.get(key);
            InventoryBalance balance = balanceMap.get(key);

            jdbcReservationOperations.updateInventoryBalanceFulfill(balance.getId(), organizationId, fulfillQty);
            jdbcReservationOperations.insertInventoryLedgerEntry(
                    UUID.randomUUID(), organizationId, txId, entryNumber++, key.productId(), key.warehouseId(),
                    fulfillQty.negate(), fulfillQty.negate()
            );
        }

        // 8. Mark reservation CONSUMED
        jdbcReservationOperations.updateReservationStatus(organizationId, res.id(), ReservationStatus.CONSUMED);

        // 9. Mark order FULFILLED
        jdbcOrderOperations.updateOrderStatus(organizationId, orderId, OrderStatus.FULFILLED);

        OrderResponse updated = jdbcOrderOperations.findOrderSummary(organizationId, orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));

        auditLogService.logOrderFulfilled(
                organizationId,
                actorUserId,
                orderId,
                updated.orderNumber(),
                res.id(),
                txId
        );
        auditLogService.logReservationConsumed(
                organizationId,
                actorUserId,
                res.id(),
                orderId,
                txId
        );

        return OperationOutcome.ok(updated, orderId);
    }

    private void ensureReservationOperationsAvailable() {
        if (this.jdbcReservationOperations == null) {
            throw new IllegalStateException("JdbcReservationOperations is required for order lifecycle operations");
        }
    }

    private static OrderResponse unwrapOrThrow(IdempotentOutcome<OrderResponse> outcome) {
        if (!outcome.isRejected()) {
            return outcome.body();
        }
        Map<String, Object> errorBody = outcome.errorBody() != null ? outcome.errorBody() : Collections.emptyMap();
        String code = Objects.toString(errorBody.get("code"), "INVALID_OPERATION");
        String message = Objects.toString(errorBody.get("message"), "Order operation rejected");

        if (outcome.statusCode() == HttpStatus.NOT_FOUND.value()) {
            throw new ResourceNotFoundException(message);
        }
        if ("INVALID_ORDER_STATE".equals(code)) {
            throw new InvalidOrderStateException(message);
        }
        if ("DUPLICATE_EXTERNAL_ORDER_REFERENCE".equals(code)) {
            throw new DuplicateResourceException(message);
        }
        if ("INSUFFICIENT_STOCK".equals(code)) {
            throw new InsufficientStockException(message);
        }
        throw new InvalidOperationException(message);
    }
}
