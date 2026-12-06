package com.stockguard.inventory.controller;

import com.stockguard.inventory.domain.DiscrepancyStatus;
import com.stockguard.inventory.dto.DiscrepancyPageResponse;
import com.stockguard.inventory.dto.DiscrepancyResponse;
import com.stockguard.inventory.dto.ReconciliationReport;
import com.stockguard.inventory.dto.ReconciliationReportResponse;
import com.stockguard.inventory.dto.UpdateDiscrepancyRequest;
import com.stockguard.inventory.service.DiscrepancyManagementService;
import com.stockguard.inventory.service.InventoryReconciliationService;
import com.stockguard.security.context.OrganizationContext;
import com.stockguard.security.context.OrganizationContextHolder;
import com.stockguard.shared.idempotency.IdempotencyService;
import com.stockguard.shared.idempotency.OperationOutcome;
import com.stockguard.shared.transaction.RetryableTransactionExecutor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Collections;
import java.util.UUID;

/**
 * REST controller providing tenant-scoped discrepancy listing, lifecycle mutations,
 * and on-demand reconciliation triggering per ADR-012 and Milestone 6 Phase 2 specifications.
 */
@RestController
@RequestMapping("/api/inventory/reconciliation")
@Profile("!test")
@Tag(name = "Reconciliation & Discrepancies", description = "On-demand ledger-vs-balance reconciliation sweeps and optimistic-locked discrepancy triage")
public class DiscrepancyController {

    private static final String SCOPE_RECONCILIATION_TRIGGER = "INVENTORY_RECONCILIATION_TRIGGER";

    private final DiscrepancyManagementService discrepancyManagementService;
    private final InventoryReconciliationService reconciliationService;
    private final IdempotencyService idempotencyService;
    private final RetryableTransactionExecutor retryableTransactionExecutor;

    public DiscrepancyController(
            DiscrepancyManagementService discrepancyManagementService,
            InventoryReconciliationService reconciliationService,
            IdempotencyService idempotencyService,
            RetryableTransactionExecutor retryableTransactionExecutor
    ) {
        this.discrepancyManagementService = discrepancyManagementService;
        this.reconciliationService = reconciliationService;
        this.idempotencyService = idempotencyService;
        this.retryableTransactionExecutor = retryableTransactionExecutor;
    }

    /**
     * Triggers an on-demand reconciliation sweep for the authenticated tenant context.
     */
    @PostMapping("/trigger")
    @PreAuthorize("hasAuthority('inventory:reconcile')")
    @Operation(summary = "Trigger an on-demand tenant reconciliation sweep", responses = {
            @ApiResponse(responseCode = "200", description = "Reconciliation sweep summary and discrepant pairs",
                    content = @Content(schema = @Schema(implementation = ReconciliationReportResponse.class)))
    })
    public ResponseEntity<?> triggerReconciliation(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest httpRequest
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        String validKey = IdempotencyService.validateMandatoryKey(idempotencyKey);

        return retryableTransactionExecutor.executeWithRetry(
                SCOPE_RECONCILIATION_TRIGGER,
                () -> idempotencyService.executeOutcome(
                        context.organizationId(),
                        context.userId(),
                        SCOPE_RECONCILIATION_TRIGGER,
                        Collections.emptyMap(),
                        validKey,
                        Collections.emptyMap(),
                        ReconciliationReportResponse.class,
                        () -> {
                            ReconciliationReport report = reconciliationService.reconcile(context.organizationId());
                            discrepancyManagementService.syncDiscrepancies(context.organizationId(), report);
                            return OperationOutcome.ok(ReconciliationReportResponse.from(report), context.organizationId());
                        }
                )
        ).toResponseEntity(httpRequest.getRequestURI());
    }

    /**
     * Lists discrepancies with deterministic ordering, filtering, and pagination.
     */
    @GetMapping("/discrepancies")
    @PreAuthorize("hasAuthority('inventory:discrepancy:view')")
    public ResponseEntity<DiscrepancyPageResponse> listDiscrepancies(
            @RequestParam(name = "status", required = false) DiscrepancyStatus status,
            @RequestParam(name = "productId", required = false) UUID productId,
            @RequestParam(name = "warehouseId", required = false) UUID warehouseId,
            @RequestParam(name = "assignedToUserId", required = false) UUID assignedToUserId,
            @RequestParam(name = "limit", defaultValue = "50") int limit,
            @RequestParam(name = "offset", defaultValue = "0") int offset
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        DiscrepancyPageResponse response = discrepancyManagementService.listDiscrepancies(
                context.organizationId(), status, productId, warehouseId, assignedToUserId, limit, offset
        );
        return ResponseEntity.ok(response);
    }

    /**
     * Retrieves a single discrepancy by its identifier within the tenant boundary.
     */
    @GetMapping("/discrepancies/{id}")
    @PreAuthorize("hasAuthority('inventory:discrepancy:view')")
    public ResponseEntity<DiscrepancyResponse> getDiscrepancy(@PathVariable("id") UUID id) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        DiscrepancyResponse response = discrepancyManagementService.getDiscrepancy(context.organizationId(), id);
        return ResponseEntity.ok(response);
    }

    /**
     * Updates discrepancy status, assignment, and notes per the transition matrix.
     */
    @PatchMapping("/discrepancies/{id}")
    @PreAuthorize("hasAuthority('inventory:reconcile')")
    public ResponseEntity<DiscrepancyResponse> updateDiscrepancy(
            @PathVariable("id") UUID id,
            @Valid @RequestBody UpdateDiscrepancyRequest request
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        DiscrepancyResponse response = discrepancyManagementService.updateDiscrepancy(
                context.organizationId(),
                context.userId(),
                id,
                request
        );
        return ResponseEntity.ok(response);
    }
}
