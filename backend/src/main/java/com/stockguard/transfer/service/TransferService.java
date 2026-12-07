package com.stockguard.transfer.service;

import com.stockguard.audit.service.AuditLogService;
import com.stockguard.inventory.domain.InventoryBalance;
import com.stockguard.inventory.domain.ReferenceType;
import com.stockguard.inventory.domain.TransactionType;
import com.stockguard.inventory.repository.JdbcInventoryOperations;
import com.stockguard.inventory.repository.JdbcInventoryOperations.LockedProductPolicy;
import com.stockguard.inventory.repository.JdbcInventoryOperations.LockedWarehouseInfo;
import com.stockguard.inventory.repository.JdbcInventoryOperations.ProductWarehouseKey;
import com.stockguard.product.repository.ProductRepository;
import com.stockguard.shared.exception.InsufficientStockException;
import com.stockguard.shared.exception.InvalidOperationException;
import com.stockguard.shared.exception.ResourceNotFoundException;
import com.stockguard.shared.idempotency.IdempotencyService;
import com.stockguard.shared.idempotency.IdempotencyService.IdempotentOutcome;
import com.stockguard.shared.idempotency.OperationOutcome;
import com.stockguard.shared.transaction.RetryableTransactionExecutor;
import com.stockguard.shared.validation.NumericQuantityValidator;
import com.stockguard.transfer.dto.CreateTransferRequest;
import com.stockguard.transfer.dto.TransferItemRequest;
import com.stockguard.transfer.dto.TransferItemResponse;
import com.stockguard.transfer.dto.TransferResponse;
import com.stockguard.warehouse.repository.WarehouseRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

/**
 * Service managing atomic, multi-item inter-warehouse inventory transfers.
 */
@Service
public class TransferService {

    private static final String SCOPE_TRANSFER = "INVENTORY_TRANSFER";

    private final JdbcInventoryOperations jdbcInventoryOperations;
    private final IdempotencyService idempotencyService;
    private final RetryableTransactionExecutor retryableTransactionExecutor;
    private final AuditLogService auditLogService;

    @Autowired
    public TransferService(
            JdbcInventoryOperations jdbcInventoryOperations,
            IdempotencyService idempotencyService,
            RetryableTransactionExecutor retryableTransactionExecutor,
            AuditLogService auditLogService
    ) {
        this.jdbcInventoryOperations = Objects.requireNonNull(jdbcInventoryOperations, "jdbcInventoryOperations must not be null");
        this.idempotencyService = Objects.requireNonNull(idempotencyService, "idempotencyService must not be null");
        this.retryableTransactionExecutor = Objects.requireNonNull(retryableTransactionExecutor, "retryableTransactionExecutor must not be null");
        this.auditLogService = Objects.requireNonNull(auditLogService, "auditLogService must not be null");
    }

    public TransferService(
            JdbcInventoryOperations jdbcInventoryOperations,
            ProductRepository productRepository,
            WarehouseRepository warehouseRepository,
            IdempotencyService idempotencyService,
            PlatformTransactionManager transactionManager,
            AuditLogService auditLogService
    ) {
        this(
                jdbcInventoryOperations,
                idempotencyService,
                new RetryableTransactionExecutor(Objects.requireNonNull(transactionManager, "transactionManager must not be null")),
                auditLogService
        );
    }

    @Transactional(readOnly = true)
    public TransferResponse getTransfer(UUID organizationId, UUID transferId) {
        return jdbcInventoryOperations.findTransferById(organizationId, transferId)
                .orElseThrow(() -> new ResourceNotFoundException("Transfer not found: " + transferId));
    }

    @Transactional(readOnly = true)
    public List<TransferResponse> listTransfers(UUID organizationId, UUID warehouseId, int limit) {
        int boundedLimit = Math.max(1, Math.min(limit, 200));
        return jdbcInventoryOperations.listRecentTransfers(organizationId, warehouseId, boundedLimit);
    }

    public IdempotentOutcome<TransferResponse> transferStockOutcome(
            UUID organizationId,
            UUID actorUserId,
            CreateTransferRequest request,
            String idempotencyKey
    ) {
        validateSyntacticRequest(request);
        String validKey = IdempotencyService.validateMandatoryKey(idempotencyKey);

        return retryableTransactionExecutor.executeWithRetry(
                SCOPE_TRANSFER,
                () -> idempotencyService.executeOutcome(
                        organizationId,
                        actorUserId,
                        SCOPE_TRANSFER,
                        Collections.emptyMap(),
                        validKey,
                        request,
                        TransferResponse.class,
                        () -> executeTransferOutcome(organizationId, actorUserId, request)
                )
        );
    }

    public TransferResponse transferStock(
            UUID organizationId,
            UUID actorUserId,
            CreateTransferRequest request,
            String idempotencyKey
    ) {
        return unwrapOrThrow(transferStockOutcome(organizationId, actorUserId, request, idempotencyKey));
    }

    private OperationOutcome<TransferResponse> executeTransferOutcome(
            UUID organizationId,
            UUID actorUserId,
            CreateTransferRequest request
    ) {
        // 1. Tier 3: Acquire FOR SHARE locks on warehouses in canonical order (id ASC)
        List<LockedWarehouseInfo> lockedWarehouses = jdbcInventoryOperations.lockAndGetWarehouses(
                organizationId, request.sourceWarehouseId(), request.destinationWarehouseId()
        );
        Map<UUID, LockedWarehouseInfo> whMap = new HashMap<>();
        for (LockedWarehouseInfo w : lockedWarehouses) {
            whMap.put(w.id(), w);
        }

        LockedWarehouseInfo srcWh = whMap.get(request.sourceWarehouseId());
        if (srcWh == null) {
            return OperationOutcome.rejected(
                    HttpStatus.NOT_FOUND, "SOURCE_WAREHOUSE_NOT_FOUND",
                    "Source warehouse not found: " + request.sourceWarehouseId(),
                    request.sourceWarehouseId(), Collections.emptyMap()
            );
        }
        if (!srcWh.active()) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT, "SOURCE_WAREHOUSE_INACTIVE",
                    "Source warehouse is inactive: " + srcWh.code(),
                    srcWh.id(), Map.of("warehouseCode", srcWh.code())
            );
        }

        LockedWarehouseInfo dstWh = whMap.get(request.destinationWarehouseId());
        if (dstWh == null) {
            return OperationOutcome.rejected(
                    HttpStatus.NOT_FOUND, "DESTINATION_WAREHOUSE_NOT_FOUND",
                    "Destination warehouse not found: " + request.destinationWarehouseId(),
                    request.destinationWarehouseId(), Collections.emptyMap()
            );
        }
        if (!dstWh.active()) {
            return OperationOutcome.rejected(
                    HttpStatus.CONFLICT, "DESTINATION_WAREHOUSE_INACTIVE",
                    "Destination warehouse is inactive: " + dstWh.code(),
                    dstWh.id(), Map.of("warehouseCode", dstWh.code())
            );
        }

        // 2. Tier 4: Acquire FOR SHARE locks on products in canonical order (id ASC) & validate quantities
        List<UUID> productIds = request.items().stream().map(TransferItemRequest::productId).toList();
        List<LockedProductPolicy> lockedProducts = jdbcInventoryOperations.lockAndGetProductPolicies(organizationId, productIds);
        Map<UUID, LockedProductPolicy> prodMap = new HashMap<>();
        for (LockedProductPolicy p : lockedProducts) {
            prodMap.put(p.id(), p);
        }

        Map<UUID, BigDecimal> validatedQtyByProduct = new LinkedHashMap<>();
        for (TransferItemRequest item : request.items()) {
            LockedProductPolicy p = prodMap.get(item.productId());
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
            try {
                BigDecimal validatedQty = NumericQuantityValidator.validatePositive(
                        item.quantity(), "quantity", p.allowFractional()
                );
                validatedQtyByProduct.put(p.id(), validatedQty);
            } catch (InvalidOperationException ex) {
                return OperationOutcome.rejected(
                        HttpStatus.BAD_REQUEST, "INVALID_QUANTITY",
                        ex.getMessage(),
                        p.id(), Map.of("allowFractional", p.allowFractional())
                );
            }
        }

        // 3. Tier 5: Lock existing balance rows canonically (product_id ASC, warehouse_id ASC) without creating orphans
        List<InventoryBalance> existingBalances = jdbcInventoryOperations.lockAndGetExistingBalancesForWarehouses(
                organizationId, productIds, request.sourceWarehouseId(), request.destinationWarehouseId()
        );
        Map<ProductWarehouseKey, InventoryBalance> balanceMap = new HashMap<>();
        for (InventoryBalance b : existingBalances) {
            balanceMap.put(new ProductWarehouseKey(b.getProductId(), b.getWarehouseId()), b);
        }

        // 4. Verify source available stock (never consume reserved stock)
        for (TransferItemRequest item : request.items()) {
            BigDecimal requestedQty = validatedQtyByProduct.get(item.productId());
            InventoryBalance sourceBalance = balanceMap.get(
                    new ProductWarehouseKey(item.productId(), request.sourceWarehouseId())
            );
            BigDecimal onHand = sourceBalance != null ? sourceBalance.getOnHandDecimal() : BigDecimal.ZERO;
            BigDecimal reserved = sourceBalance != null ? sourceBalance.getReservedDecimal() : BigDecimal.ZERO;
            BigDecimal availableStock = onHand.subtract(reserved);
            if (availableStock.compareTo(requestedQty) < 0) {
                return OperationOutcome.rejected(
                        HttpStatus.CONFLICT,
                        "INSUFFICIENT_STOCK",
                        "Insufficient available stock for product " + item.productId()
                                + " at source warehouse " + request.sourceWarehouseId()
                                + ": requested " + NumericQuantityValidator.toPlainString(requestedQty)
                                + ", available " + NumericQuantityValidator.toPlainString(availableStock)
                                + " (onHand=" + NumericQuantityValidator.toPlainString(onHand)
                                + ", reserved=" + NumericQuantityValidator.toPlainString(reserved) + ")",
                        item.productId(),
                        Map.of(
                                "productId", item.productId().toString(),
                                "sourceWarehouseId", request.sourceWarehouseId().toString(),
                                "requested", NumericQuantityValidator.toPlainString(requestedQty),
                                "available", NumericQuantityValidator.toPlainString(availableStock)
                        )
                );
            }
        }

        // 5. Sort deterministically and ensure destination balance rows exist
        List<TransferItemRequest> sortedItems = new ArrayList<>(request.items());
        sortedItems.sort(Comparator.comparing(TransferItemRequest::productId));

        for (TransferItemRequest item : sortedItems) {
            ProductWarehouseKey dstKey = new ProductWarehouseKey(item.productId(), request.destinationWarehouseId());
            if (!balanceMap.containsKey(dstKey)) {
                balanceMap.put(dstKey, jdbcInventoryOperations.lockAndGetBalance(
                        organizationId, item.productId(), request.destinationWarehouseId()
                ));
            }
        }

        // 6. Update source and destination balances atomically
        for (TransferItemRequest item : sortedItems) {
            BigDecimal qty = validatedQtyByProduct.get(item.productId());
            InventoryBalance sourceBalance = balanceMap.get(
                    new ProductWarehouseKey(item.productId(), request.sourceWarehouseId())
            );
            InventoryBalance destBalance = balanceMap.get(
                    new ProductWarehouseKey(item.productId(), request.destinationWarehouseId())
            );

            jdbcInventoryOperations.updateBalance(sourceBalance.getId(), organizationId, qty.negate(), BigDecimal.ZERO);
            jdbcInventoryOperations.updateBalance(destBalance.getId(), organizationId, qty, BigDecimal.ZERO);
        }

        // 7. Create transfer header & items
        UUID transferId = UUID.randomUUID();
        jdbcInventoryOperations.insertTransfer(
                transferId, organizationId, request.sourceWarehouseId(), request.destinationWarehouseId(),
                request.notes(), actorUserId
        );

        List<TransferItemResponse> createdItemResponses = new ArrayList<>(sortedItems.size());
        List<TransferItemEntityInfo> createdItemsInfo = new ArrayList<>(sortedItems.size());
        Instant now = Instant.now();

        for (TransferItemRequest item : sortedItems) {
            BigDecimal qty = NumericQuantityValidator.normalize(validatedQtyByProduct.get(item.productId()));
            UUID itemId = UUID.randomUUID();
            jdbcInventoryOperations.insertTransferItem(itemId, organizationId, transferId, item.productId(), qty);
            createdItemResponses.add(new TransferItemResponse(itemId, item.productId(), qty, now));
            createdItemsInfo.add(new TransferItemEntityInfo(itemId, item.productId(), qty));
        }

        // 8. Create TRANSFER inventory transaction header & symmetric 2N ledger entries
        UUID transactionId = UUID.randomUUID();
        jdbcInventoryOperations.insertTransaction(
                transactionId, organizationId, TransactionType.TRANSFER.name(),
                ReferenceType.TRANSFER.name(), transferId, request.notes(), actorUserId
        );

        List<CreatedLedgerEntryInfo> createdLedgers = new ArrayList<>(createdItemsInfo.size() * 2);
        for (int i = 0; i < createdItemsInfo.size(); i++) {
            TransferItemEntityInfo item = createdItemsInfo.get(i);
            int entryNumberOut = (2 * i) + 1;
            int entryNumberIn = (2 * i) + 2;

            UUID entryIdOut = UUID.randomUUID();
            BigDecimal outDelta = item.quantity().negate();
            jdbcInventoryOperations.insertTransferLedgerEntry(
                    entryIdOut, organizationId, transactionId, entryNumberOut,
                    item.productId(), request.sourceWarehouseId(), outDelta, BigDecimal.ZERO, item.id(), "OUT"
            );
            createdLedgers.add(new CreatedLedgerEntryInfo(
                    entryIdOut, entryNumberOut, item.id(), item.productId(),
                    request.sourceWarehouseId(), outDelta, BigDecimal.ZERO, "OUT"
            ));

            UUID entryIdIn = UUID.randomUUID();
            jdbcInventoryOperations.insertTransferLedgerEntry(
                    entryIdIn, organizationId, transactionId, entryNumberIn,
                    item.productId(), request.destinationWarehouseId(), item.quantity(), BigDecimal.ZERO, item.id(), "IN"
            );
            createdLedgers.add(new CreatedLedgerEntryInfo(
                    entryIdIn, entryNumberIn, item.id(), item.productId(),
                    request.destinationWarehouseId(), item.quantity(), BigDecimal.ZERO, "IN"
            ));
        }

        verifyTransferIntegrity(
                request.sourceWarehouseId(),
                request.destinationWarehouseId(),
                createdItemsInfo,
                createdLedgers
        );

        List<Map<String, Object>> itemSummaries = new ArrayList<>(sortedItems.size());
        for (TransferItemEntityInfo item : createdItemsInfo) {
            itemSummaries.add(Map.of("productId", item.productId().toString(), "quantity", item.quantity()));
        }
        auditLogService.logTransferExecuted(
                organizationId, actorUserId, transferId,
                request.sourceWarehouseId(), request.destinationWarehouseId(),
                sortedItems.size(), transactionId, itemSummaries
        );

        TransferResponse response = new TransferResponse(
                transferId, organizationId, request.sourceWarehouseId(), request.destinationWarehouseId(),
                request.notes(), actorUserId, now, now, transactionId, createdItemResponses
        );
        return OperationOutcome.created(response, transferId);
    }

    private void validateSyntacticRequest(CreateTransferRequest request) {
        if (request == null) {
            throw new InvalidOperationException("Transfer request cannot be null");
        }
        if (request.sourceWarehouseId() == null || request.destinationWarehouseId() == null) {
            throw new InvalidOperationException("Source and destination warehouses are required");
        }
        if (request.sourceWarehouseId().equals(request.destinationWarehouseId())) {
            throw new InvalidOperationException("Source and destination warehouses cannot be the same");
        }
        if (request.items() == null || request.items().isEmpty()) {
            throw new InvalidOperationException("Transfer items list cannot be empty");
        }

        Set<UUID> seenProducts = new HashSet<>();
        for (TransferItemRequest item : request.items()) {
            if (item.productId() == null) {
                throw new InvalidOperationException("Product ID cannot be null");
            }
            if (item.quantity() == null || item.quantity().compareTo(BigDecimal.ZERO) <= 0) {
                throw new InvalidOperationException("Quantity must be greater than zero for product: " + item.productId());
            }
            if (!seenProducts.add(item.productId())) {
                throw new InvalidOperationException("Duplicate product ID in transfer request: " + item.productId());
            }
        }
    }

    private void verifyTransferIntegrity(
            UUID sourceWarehouseId,
            UUID destinationWarehouseId,
            List<TransferItemEntityInfo> items,
            List<CreatedLedgerEntryInfo> ledgers
    ) {
        if (ledgers.size() != items.size() * 2) {
            throw new IllegalStateException(
                    "Transfer ledger count mismatch: expected " + (items.size() * 2) + " but got " + ledgers.size()
            );
        }

        BigDecimal netOnHandDelta = BigDecimal.ZERO;
        BigDecimal netReservedDelta = BigDecimal.ZERO;

        for (TransferItemEntityInfo item : items) {
            CreatedLedgerEntryInfo outEntry = ledgers.stream()
                    .filter(l -> l.transferItemId().equals(item.id()) && "OUT".equals(l.direction()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("Missing OUT ledger entry for item " + item.id()));
            CreatedLedgerEntryInfo inEntry = ledgers.stream()
                    .filter(l -> l.transferItemId().equals(item.id()) && "IN".equals(l.direction()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("Missing IN ledger entry for item " + item.id()));

            if (!outEntry.warehouseId().equals(sourceWarehouseId)) {
                throw new IllegalStateException("OUT ledger warehouse mismatch for item " + item.id());
            }
            if (!inEntry.warehouseId().equals(destinationWarehouseId)) {
                throw new IllegalStateException("IN ledger warehouse mismatch for item " + item.id());
            }
            if (!outEntry.productId().equals(item.productId()) || !inEntry.productId().equals(item.productId())) {
                throw new IllegalStateException("Product mismatch in ledger entries for item " + item.id());
            }
            if (outEntry.onHandDelta().compareTo(item.quantity().negate()) != 0
                    || inEntry.onHandDelta().compareTo(item.quantity()) != 0) {
                throw new IllegalStateException("Quantity delta mismatch in ledger entries for item " + item.id());
            }
            if (outEntry.reservedDelta().compareTo(BigDecimal.ZERO) != 0
                    || inEntry.reservedDelta().compareTo(BigDecimal.ZERO) != 0) {
                throw new IllegalStateException("Reserved delta must be 0 for transfer entries");
            }
        }

        for (CreatedLedgerEntryInfo ledger : ledgers) {
            netOnHandDelta = netOnHandDelta.add(ledger.onHandDelta());
            netReservedDelta = netReservedDelta.add(ledger.reservedDelta());
        }

        if (netOnHandDelta.compareTo(BigDecimal.ZERO) != 0 || netReservedDelta.compareTo(BigDecimal.ZERO) != 0) {
            throw new IllegalStateException(
                    "Stock conservation invariant violated: netOnHandDelta=" + netOnHandDelta
                            + ", netReservedDelta=" + netReservedDelta
            );
        }
    }

    public static boolean isTransientLockFailure(Throwable ex) {
        return RetryableTransactionExecutor.isTransientLockFailure(ex);
    }

    private static TransferResponse unwrapOrThrow(IdempotentOutcome<TransferResponse> outcome) {
        if (!outcome.isRejected()) {
            return outcome.body();
        }
        Map<String, Object> errorBody = outcome.errorBody() != null ? outcome.errorBody() : Collections.emptyMap();
        String code = Objects.toString(errorBody.get("code"), "INVALID_OPERATION");
        String message = Objects.toString(errorBody.get("message"), "Transfer rejected");

        if (outcome.statusCode() == HttpStatus.NOT_FOUND.value()) {
            throw new ResourceNotFoundException(message);
        }
        if ("INSUFFICIENT_STOCK".equals(code)) {
            throw new InsufficientStockException(message);
        }
        throw new InvalidOperationException(message);
    }

    private record TransferItemEntityInfo(UUID id, UUID productId, BigDecimal quantity) {}

    private record CreatedLedgerEntryInfo(
            UUID id,
            int entryNumber,
            UUID transferItemId,
            UUID productId,
            UUID warehouseId,
            BigDecimal onHandDelta,
            BigDecimal reservedDelta,
            String direction
    ) {}
}
