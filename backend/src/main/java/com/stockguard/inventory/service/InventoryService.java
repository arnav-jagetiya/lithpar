package com.stockguard.inventory.service;

import com.stockguard.audit.service.AuditLogService;
import com.stockguard.inventory.domain.InventoryBalance;
import com.stockguard.inventory.domain.ReferenceType;
import com.stockguard.inventory.domain.TransactionType;
import com.stockguard.inventory.dto.AdjustStockRequest;
import com.stockguard.inventory.dto.InventoryBalanceResponse;
import com.stockguard.inventory.dto.InventoryTransactionResponse;
import com.stockguard.inventory.dto.LedgerEntryDto;
import com.stockguard.inventory.dto.OpeningBalanceRequest;
import com.stockguard.inventory.dto.ReceiveStockRequest;
import com.stockguard.inventory.repository.InventoryBalanceRepository;
import com.stockguard.inventory.repository.JdbcInventoryOperations;
import com.stockguard.shared.exception.InsufficientStockException;
import com.stockguard.shared.exception.InvalidOperationException;
import com.stockguard.shared.exception.ResourceNotFoundException;
import com.stockguard.shared.idempotency.IdempotencyService;
import com.stockguard.shared.idempotency.IdempotencyService.IdempotentOutcome;
import com.stockguard.shared.idempotency.OperationOutcome;
import com.stockguard.shared.transaction.RetryableTransactionExecutor;
import com.stockguard.shared.validation.NumericQuantityValidator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
@Profile("!test")
public class InventoryService {

    private static final String SCOPE_OPENING_BALANCE = "INVENTORY_OPENING_BALANCE";
    private static final String SCOPE_RECEIPT = "INVENTORY_RECEIPT";
    private static final String SCOPE_ADJUSTMENT = "INVENTORY_ADJUSTMENT";

    private final JdbcInventoryOperations jdbcInventoryOperations;
    private final InventoryBalanceRepository balanceRepository;
    private final IdempotencyService idempotencyService;
    private final RetryableTransactionExecutor retryableTransactionExecutor;
    private final AuditLogService auditLogService;

    @Autowired
    public InventoryService(
            JdbcInventoryOperations jdbcInventoryOperations,
            InventoryBalanceRepository balanceRepository,
            IdempotencyService idempotencyService,
            RetryableTransactionExecutor retryableTransactionExecutor,
            AuditLogService auditLogService
    ) {
        this.jdbcInventoryOperations = Objects.requireNonNull(jdbcInventoryOperations, "jdbcInventoryOperations must not be null");
        this.balanceRepository = Objects.requireNonNull(balanceRepository, "balanceRepository must not be null");
        this.idempotencyService = Objects.requireNonNull(idempotencyService, "idempotencyService must not be null");
        this.retryableTransactionExecutor = Objects.requireNonNull(retryableTransactionExecutor, "retryableTransactionExecutor must not be null");
        this.auditLogService = Objects.requireNonNull(auditLogService, "auditLogService must not be null");
    }

    @Transactional(readOnly = true)
    public List<InventoryBalanceResponse> getBalances(UUID organizationId, UUID productId, UUID warehouseId) {
        if (productId != null && warehouseId != null) {
            return balanceRepository.findByOrganizationIdAndProductIdAndWarehouseId(organizationId, productId, warehouseId)
                    .map(InventoryBalanceResponse::fromDomain)
                    .map(List::of)
                    .orElseGet(List::of);
        } else if (productId != null) {
            return balanceRepository.findAllByOrganizationIdAndProductId(organizationId, productId).stream()
                    .map(InventoryBalanceResponse::fromDomain)
                    .toList();
        } else if (warehouseId != null) {
            return balanceRepository.findAllByOrganizationIdAndWarehouseId(organizationId, warehouseId).stream()
                    .map(InventoryBalanceResponse::fromDomain)
                    .toList();
        } else {
            return balanceRepository.findAllByOrganizationId(organizationId).stream()
                    .map(InventoryBalanceResponse::fromDomain)
                    .toList();
        }
    }

    @Transactional(readOnly = true)
    public InventoryBalanceResponse getBalance(UUID organizationId, UUID productId, UUID warehouseId) {
        return balanceRepository.findByOrganizationIdAndProductIdAndWarehouseId(organizationId, productId, warehouseId)
                .map(InventoryBalanceResponse::fromDomain)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Inventory balance not found for product " + productId + " and warehouse " + warehouseId
                ));
    }

    public IdempotentOutcome<InventoryTransactionResponse> recordOpeningBalanceOutcome(
            UUID organizationId,
            UUID actorUserId,
            OpeningBalanceRequest request,
            String idempotencyKey
    ) {
        String validKey = IdempotencyService.validateMandatoryKey(idempotencyKey);
        return retryableTransactionExecutor.executeWithRetry(
                SCOPE_OPENING_BALANCE,
                () -> idempotencyService.executeOutcome(
                        organizationId,
                        actorUserId,
                        SCOPE_OPENING_BALANCE,
                        Collections.emptyMap(),
                        validKey,
                        request,
                        InventoryTransactionResponse.class,
                        () -> executeOpeningBalance(organizationId, actorUserId, request)
                )
        );
    }

    public InventoryTransactionResponse recordOpeningBalance(
            UUID organizationId,
            UUID actorUserId,
            OpeningBalanceRequest request,
            String idempotencyKey
    ) {
        return unwrapOrThrow(recordOpeningBalanceOutcome(organizationId, actorUserId, request, idempotencyKey));
    }

    public IdempotentOutcome<InventoryTransactionResponse> receiveStockOutcome(
            UUID organizationId,
            UUID actorUserId,
            ReceiveStockRequest request,
            String idempotencyKey
    ) {
        String validKey = IdempotencyService.validateMandatoryKey(idempotencyKey);
        return retryableTransactionExecutor.executeWithRetry(
                SCOPE_RECEIPT,
                () -> idempotencyService.executeOutcome(
                        organizationId,
                        actorUserId,
                        SCOPE_RECEIPT,
                        Collections.emptyMap(),
                        validKey,
                        request,
                        InventoryTransactionResponse.class,
                        () -> executeReceiveStock(organizationId, actorUserId, request)
                )
        );
    }

    public InventoryTransactionResponse receiveStock(
            UUID organizationId,
            UUID actorUserId,
            ReceiveStockRequest request,
            String idempotencyKey
    ) {
        return unwrapOrThrow(receiveStockOutcome(organizationId, actorUserId, request, idempotencyKey));
    }

    public IdempotentOutcome<InventoryTransactionResponse> adjustStockOutcome(
            UUID organizationId,
            UUID actorUserId,
            AdjustStockRequest request,
            String idempotencyKey
    ) {
        String validKey = IdempotencyService.validateMandatoryKey(idempotencyKey);
        return retryableTransactionExecutor.executeWithRetry(
                SCOPE_ADJUSTMENT,
                () -> idempotencyService.executeOutcome(
                        organizationId,
                        actorUserId,
                        SCOPE_ADJUSTMENT,
                        Collections.emptyMap(),
                        validKey,
                        request,
                        InventoryTransactionResponse.class,
                        () -> executeAdjustStock(organizationId, actorUserId, request)
                )
        );
    }

    public InventoryTransactionResponse adjustStock(
            UUID organizationId,
            UUID actorUserId,
            AdjustStockRequest request,
            String idempotencyKey
    ) {
        return unwrapOrThrow(adjustStockOutcome(organizationId, actorUserId, request, idempotencyKey));
    }

    @Transactional(readOnly = true)
    public List<InventoryTransactionResponse> listTransactions(UUID organizationId, int limit) {
        int boundedLimit = Math.max(1, Math.min(limit, 200));
        return jdbcInventoryOperations.listRecentTransactions(organizationId, boundedLimit);
    }

    @Transactional(readOnly = true)
    public InventoryTransactionResponse getTransaction(UUID organizationId, UUID transactionId) {
        return jdbcInventoryOperations.getTransaction(organizationId, transactionId)
                .orElseThrow(() -> new ResourceNotFoundException("Inventory transaction not found: " + transactionId));
    }

    private OperationOutcome<InventoryTransactionResponse> executeOpeningBalance(
            UUID organizationId,
            UUID actorUserId,
            OpeningBalanceRequest request
    ) {
        PreconditionCheck check = lockAndValidatePreconditions(
                organizationId, request.productId(), request.warehouseId(), request.quantity(), false
        );
        if (check.rejection() != null) {
            return check.rejection();
        }
        BigDecimal quantity = check.validatedQuantity();

        // Check historical opening balance BEFORE ensuring/inserting a balance row to avoid orphan (0,0) rows on rejection.
        if (jdbcInventoryOperations.hasOpeningBalanceBeenRecorded(organizationId, request.productId(), request.warehouseId())) {
            return duplicateOpeningBalanceRejection(request.productId(), request.warehouseId());
        }

        // Acquire row lock in canonical order (serializes concurrent initial opening-balance attempts).
        InventoryBalance balance = jdbcInventoryOperations.lockAndGetBalance(
                organizationId, request.productId(), request.warehouseId()
        );

        if (jdbcInventoryOperations.hasOpeningBalanceBeenRecorded(organizationId, request.productId(), request.warehouseId())) {
            return duplicateOpeningBalanceRejection(request.productId(), request.warehouseId());
        }
        if (balance.getOnHandDecimal().compareTo(BigDecimal.ZERO) > 0
                || balance.getReservedDecimal().compareTo(BigDecimal.ZERO) > 0) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT,
                    "OPENING_BALANCE_EXISTS",
                    "Cannot record opening balance when stock is already present for product " + request.productId()
                            + " at warehouse " + request.warehouseId() + ". Use RECEIPT or ADJUSTMENT instead.",
                    request.productId(),
                    Collections.emptyMap()
            );
        }

        UUID txId = UUID.randomUUID();
        UUID entryId = UUID.randomUUID();

        jdbcInventoryOperations.updateBalance(balance.getId(), organizationId, quantity, BigDecimal.ZERO);
        jdbcInventoryOperations.insertTransaction(
                txId,
                organizationId,
                TransactionType.OPENING_BALANCE.name(),
                null,
                null,
                request.notes(),
                actorUserId
        );
        jdbcInventoryOperations.insertLedgerEntry(
                entryId,
                organizationId,
                txId,
                1,
                request.productId(),
                request.warehouseId(),
                quantity,
                BigDecimal.ZERO
        );

        auditLogService.logOpeningBalance(
                organizationId,
                actorUserId,
                request.productId(),
                request.warehouseId(),
                balance.getOnHandDecimal(),
                balance.getReservedDecimal(),
                quantity,
                request.notes(),
                txId
        );

        LedgerEntryDto entryDto = new LedgerEntryDto(
                entryId,
                1,
                request.productId(),
                request.warehouseId(),
                quantity,
                BigDecimal.ZERO,
                Instant.now()
        );

        InventoryTransactionResponse response = new InventoryTransactionResponse(
                txId,
                organizationId,
                TransactionType.OPENING_BALANCE.name(),
                null,
                null,
                request.notes(),
                actorUserId,
                Instant.now(),
                List.of(entryDto)
        );
        return OperationOutcome.created(response, txId);
    }

    private OperationOutcome<InventoryTransactionResponse> executeReceiveStock(
            UUID organizationId,
            UUID actorUserId,
            ReceiveStockRequest request
    ) {
        PreconditionCheck check = lockAndValidatePreconditions(
                organizationId, request.productId(), request.warehouseId(), request.quantity(), false
        );
        if (check.rejection() != null) {
            return check.rejection();
        }
        BigDecimal quantity = check.validatedQuantity();

        InventoryBalance balance = jdbcInventoryOperations.lockAndGetBalance(
                organizationId,
                request.productId(),
                request.warehouseId()
        );

        UUID txId = UUID.randomUUID();
        UUID entryId = UUID.randomUUID();
        String refType = request.referenceId() != null ? ReferenceType.MANUAL.name() : null;

        jdbcInventoryOperations.updateBalance(balance.getId(), organizationId, quantity, BigDecimal.ZERO);
        jdbcInventoryOperations.insertTransaction(
                txId,
                organizationId,
                TransactionType.RECEIPT.name(),
                refType,
                request.referenceId(),
                request.notes(),
                actorUserId
        );
        jdbcInventoryOperations.insertLedgerEntry(
                entryId,
                organizationId,
                txId,
                1,
                request.productId(),
                request.warehouseId(),
                quantity,
                BigDecimal.ZERO
        );

        auditLogService.logStockReceipt(
                organizationId,
                actorUserId,
                request.productId(),
                request.warehouseId(),
                balance.getOnHandDecimal(),
                balance.getReservedDecimal(),
                quantity,
                request.referenceId() != null ? request.referenceId().toString() : null,
                request.notes(),
                txId
        );

        LedgerEntryDto entryDto = new LedgerEntryDto(
                entryId,
                1,
                request.productId(),
                request.warehouseId(),
                quantity,
                BigDecimal.ZERO,
                Instant.now()
        );

        InventoryTransactionResponse response = new InventoryTransactionResponse(
                txId,
                organizationId,
                TransactionType.RECEIPT.name(),
                refType,
                request.referenceId(),
                request.notes(),
                actorUserId,
                Instant.now(),
                List.of(entryDto)
        );
        return OperationOutcome.created(response, txId);
    }

    private OperationOutcome<InventoryTransactionResponse> executeAdjustStock(
            UUID organizationId,
            UUID actorUserId,
            AdjustStockRequest request
    ) {
        PreconditionCheck check = lockAndValidatePreconditions(
                organizationId, request.productId(), request.warehouseId(), request.delta(), true
        );
        if (check.rejection() != null) {
            return check.rejection();
        }
        BigDecimal delta = check.validatedQuantity();

        Optional<InventoryBalance> existingOpt = jdbcInventoryOperations.findAndLockBalanceOptional(
                organizationId, request.productId(), request.warehouseId()
        );
        if (existingOpt.isEmpty() && delta.compareTo(BigDecimal.ZERO) < 0) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT,
                    "INSUFFICIENT_STOCK",
                    "Stock adjustment of " + NumericQuantityValidator.toPlainString(delta)
                            + " would result in negative on-hand inventory ("
                            + NumericQuantityValidator.toPlainString(delta) + ")",
                    request.productId(),
                    Collections.emptyMap()
            );
        }

        InventoryBalance balance = existingOpt.orElseGet(() ->
                jdbcInventoryOperations.lockAndGetBalance(organizationId, request.productId(), request.warehouseId())
        );

        BigDecimal newOnHand = balance.getOnHandDecimal().add(delta);
        if (newOnHand.compareTo(BigDecimal.ZERO) < 0) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT,
                    "INSUFFICIENT_STOCK",
                    "Stock adjustment of " + NumericQuantityValidator.toPlainString(delta)
                            + " would result in negative on-hand inventory ("
                            + NumericQuantityValidator.toPlainString(newOnHand) + ")",
                    request.productId(),
                    Collections.emptyMap()
            );
        }
        if (newOnHand.compareTo(balance.getReservedDecimal()) < 0) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT,
                    "INSUFFICIENT_STOCK",
                    "Stock adjustment of " + NumericQuantityValidator.toPlainString(delta)
                            + " would reduce on-hand inventory (" + NumericQuantityValidator.toPlainString(newOnHand)
                            + ") below current reserved holds ("
                            + NumericQuantityValidator.toPlainString(balance.getReservedDecimal()) + ")",
                    request.productId(),
                    Collections.emptyMap()
            );
        }

        UUID txId = UUID.randomUUID();
        UUID entryId = UUID.randomUUID();
        String refType = request.referenceId() != null ? ReferenceType.MANUAL.name() : null;

        jdbcInventoryOperations.updateBalance(balance.getId(), organizationId, delta, BigDecimal.ZERO);
        jdbcInventoryOperations.insertTransaction(
                txId,
                organizationId,
                TransactionType.ADJUSTMENT.name(),
                refType,
                request.referenceId(),
                request.reason(),
                actorUserId
        );
        jdbcInventoryOperations.insertLedgerEntry(
                entryId,
                organizationId,
                txId,
                1,
                request.productId(),
                request.warehouseId(),
                delta,
                BigDecimal.ZERO
        );

        auditLogService.logInventoryAdjustment(
                organizationId,
                actorUserId,
                request.productId(),
                request.warehouseId(),
                balance.getOnHandDecimal(),
                balance.getReservedDecimal(),
                delta,
                request.reason(),
                txId
        );

        LedgerEntryDto entryDto = new LedgerEntryDto(
                entryId,
                1,
                request.productId(),
                request.warehouseId(),
                delta,
                BigDecimal.ZERO,
                Instant.now()
        );

        InventoryTransactionResponse response = new InventoryTransactionResponse(
                txId,
                organizationId,
                TransactionType.ADJUSTMENT.name(),
                refType,
                request.referenceId(),
                request.reason(),
                actorUserId,
                Instant.now(),
                List.of(entryDto)
        );
        return OperationOutcome.created(response, txId);
    }

    private PreconditionCheck lockAndValidatePreconditions(
            UUID organizationId,
            UUID productId,
            UUID warehouseId,
            BigDecimal rawQuantity,
            boolean signedDelta
    ) {
        // Tier 3: Warehouse FOR SHARE before Tier 4: Product FOR SHARE
        List<JdbcInventoryOperations.LockedWarehouseInfo> warehouses =
                jdbcInventoryOperations.lockAndGetWarehouses(organizationId, warehouseId, warehouseId);
        if (warehouses.isEmpty()) {
            return new PreconditionCheck(null, OperationOutcome.rejected(
                    HttpStatus.NOT_FOUND,
                    "WAREHOUSE_NOT_FOUND",
                    "Warehouse not found: " + warehouseId,
                    warehouseId,
                    Collections.emptyMap()
            ));
        }
        JdbcInventoryOperations.LockedWarehouseInfo warehouse = warehouses.get(0);
        if (!warehouse.active()) {
            return new PreconditionCheck(null, OperationOutcome.rejected(
                    HttpStatus.CONFLICT,
                    "WAREHOUSE_INACTIVE",
                    "Warehouse is inactive: " + warehouse.code(),
                    warehouse.id(),
                    Map.of("warehouseCode", warehouse.code())
            ));
        }

        Optional<JdbcInventoryOperations.LockedProductPolicy> productOpt =
                jdbcInventoryOperations.lockProductForInventory(organizationId, productId);
        if (productOpt.isEmpty()) {
            return new PreconditionCheck(null, OperationOutcome.rejected(
                    HttpStatus.NOT_FOUND,
                    "PRODUCT_NOT_FOUND",
                    "Product not found: " + productId,
                    productId,
                    Collections.emptyMap()
            ));
        }
        JdbcInventoryOperations.LockedProductPolicy product = productOpt.get();
        if (!product.active()) {
            return new PreconditionCheck(null, OperationOutcome.rejected(
                    HttpStatus.CONFLICT,
                    "PRODUCT_INACTIVE",
                    "Product is inactive: " + product.sku(),
                    product.id(),
                    Map.of("sku", product.sku())
            ));
        }

        try {
            BigDecimal validated = signedDelta
                    ? NumericQuantityValidator.validateNonZeroDelta(rawQuantity, "delta", product.allowFractional())
                    : NumericQuantityValidator.validatePositive(rawQuantity, "quantity", product.allowFractional());
            return new PreconditionCheck(validated, null);
        } catch (InvalidOperationException ex) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("productId", product.id().toString());
            details.put("allowFractional", product.allowFractional());
            return new PreconditionCheck(null, OperationOutcome.rejected(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_QUANTITY",
                    ex.getMessage(),
                    product.id(),
                    details
            ));
        }
    }

    private OperationOutcome<InventoryTransactionResponse> duplicateOpeningBalanceRejection(
            UUID productId,
            UUID warehouseId
    ) {
        return OperationOutcome.rejected(
                HttpStatus.CONFLICT,
                "OPENING_BALANCE_EXISTS",
                "Opening balance has already been established for product " + productId
                        + " at warehouse " + warehouseId + ". Use RECEIPT or ADJUSTMENT instead.",
                productId,
                Collections.emptyMap()
        );
    }

    private static InventoryTransactionResponse unwrapOrThrow(IdempotentOutcome<InventoryTransactionResponse> outcome) {
        if (!outcome.isRejected()) {
            return outcome.body();
        }
        Map<String, Object> errorBody = outcome.errorBody() != null ? outcome.errorBody() : Collections.emptyMap();
        String code = Objects.toString(errorBody.get("code"), "INVALID_OPERATION");
        String message = Objects.toString(errorBody.get("message"), "Inventory operation rejected");

        if (outcome.statusCode() == HttpStatus.NOT_FOUND.value()) {
            throw new ResourceNotFoundException(message);
        }
        if ("INSUFFICIENT_STOCK".equals(code)) {
            throw new InsufficientStockException(message);
        }
        throw new InvalidOperationException(message);
    }

    private record PreconditionCheck(
            BigDecimal validatedQuantity,
            OperationOutcome<InventoryTransactionResponse> rejection
    ) {}
}
