package com.stockguard.inventory.controller;

import com.stockguard.inventory.dto.AdjustStockRequest;
import com.stockguard.inventory.dto.InventoryBalanceResponse;
import com.stockguard.inventory.dto.InventoryTransactionResponse;
import com.stockguard.inventory.dto.OpeningBalanceRequest;
import com.stockguard.inventory.dto.ReceiveStockRequest;
import com.stockguard.inventory.dto.ReconciliationReport;
import com.stockguard.inventory.service.InventoryReconciliationService;
import com.stockguard.inventory.service.InventoryService;
import com.stockguard.security.context.OrganizationContext;
import com.stockguard.security.context.OrganizationContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/inventory")
@Profile("!test")
public class InventoryController {

    private final InventoryService inventoryService;
    private final InventoryReconciliationService reconciliationService;

    public InventoryController(
            InventoryService inventoryService,
            InventoryReconciliationService reconciliationService
    ) {
        this.inventoryService = inventoryService;
        this.reconciliationService = reconciliationService;
    }

    @GetMapping("/balances")
    @PreAuthorize("hasAuthority('inventory:view')")
    public ResponseEntity<List<InventoryBalanceResponse>> getBalances(
            @RequestParam(name = "productId", required = false) UUID productId,
            @RequestParam(name = "warehouseId", required = false) UUID warehouseId
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        List<InventoryBalanceResponse> balances = inventoryService.getBalances(
                context.organizationId(),
                productId,
                warehouseId
        );
        return ResponseEntity.ok(balances);
    }

    @GetMapping("/balances/{productId}/{warehouseId}")
    @PreAuthorize("hasAuthority('inventory:view')")
    public ResponseEntity<InventoryBalanceResponse> getBalance(
            @PathVariable UUID productId,
            @PathVariable UUID warehouseId
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        InventoryBalanceResponse balance = inventoryService.getBalance(
                context.organizationId(),
                productId,
                warehouseId
        );
        return ResponseEntity.ok(balance);
    }

    @PostMapping("/opening-balances")
    @PreAuthorize("hasAuthority('inventory:receive')")
    public ResponseEntity<?> recordOpeningBalance(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody OpeningBalanceRequest request,
            HttpServletRequest httpRequest
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        return inventoryService.recordOpeningBalanceOutcome(
                context.organizationId(),
                context.userId(),
                request,
                idempotencyKey
        ).toResponseEntity(httpRequest.getRequestURI());
    }

    @PostMapping("/receipts")
    @PreAuthorize("hasAuthority('inventory:receive')")
    public ResponseEntity<?> receiveStock(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody ReceiveStockRequest request,
            HttpServletRequest httpRequest
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        return inventoryService.receiveStockOutcome(
                context.organizationId(),
                context.userId(),
                request,
                idempotencyKey
        ).toResponseEntity(httpRequest.getRequestURI());
    }

    @PostMapping("/adjustments")
    @PreAuthorize("hasAuthority('inventory:adjust')")
    public ResponseEntity<?> adjustStock(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody AdjustStockRequest request,
            HttpServletRequest httpRequest
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        return inventoryService.adjustStockOutcome(
                context.organizationId(),
                context.userId(),
                request,
                idempotencyKey
        ).toResponseEntity(httpRequest.getRequestURI());
    }

    @GetMapping("/transactions")
    @PreAuthorize("hasAuthority('inventory:view')")
    public ResponseEntity<List<InventoryTransactionResponse>> listTransactions(
            @RequestParam(name = "limit", defaultValue = "50") int limit
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        List<InventoryTransactionResponse> txs = inventoryService.listTransactions(context.organizationId(), limit);
        return ResponseEntity.ok(txs);
    }

    @GetMapping("/transactions/{transactionId}")
    @PreAuthorize("hasAuthority('inventory:view')")
    public ResponseEntity<InventoryTransactionResponse> getTransaction(@PathVariable UUID transactionId) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        InventoryTransactionResponse tx = inventoryService.getTransaction(context.organizationId(), transactionId);
        return ResponseEntity.ok(tx);
    }

    @GetMapping("/reconciliation")
    @PreAuthorize("hasAuthority('inventory:reconcile')")
    public ResponseEntity<ReconciliationReport> reconcile() {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        ReconciliationReport report = reconciliationService.reconcile(context.organizationId());
        return ResponseEntity.ok(report);
    }
}
