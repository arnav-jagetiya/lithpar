package com.stockguard.warehouse.service;

import com.stockguard.audit.domain.AuditAction;
import com.stockguard.audit.service.AuditLogService;
import com.stockguard.shared.exception.DuplicateResourceException;
import com.stockguard.shared.exception.ResourceConflictException;
import com.stockguard.shared.exception.ResourceNotFoundException;
import com.stockguard.shared.validation.NumericQuantityValidator;
import com.stockguard.warehouse.domain.Warehouse;
import com.stockguard.warehouse.dto.CreateWarehouseRequest;
import com.stockguard.warehouse.dto.UpdateWarehouseRequest;
import com.stockguard.warehouse.dto.WarehouseResponse;
import com.stockguard.warehouse.repository.JdbcWarehouseOperations;
import com.stockguard.warehouse.repository.WarehouseRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@Profile("!test")
@Transactional
public class WarehouseService {

    private final WarehouseRepository warehouseRepository;
    private final JdbcWarehouseOperations jdbcWarehouseOperations;
    private final AuditLogService auditLogService;

    @Autowired
    public WarehouseService(
            WarehouseRepository warehouseRepository,
            JdbcWarehouseOperations jdbcWarehouseOperations,
            AuditLogService auditLogService
    ) {
        this.warehouseRepository = warehouseRepository;
        this.jdbcWarehouseOperations = jdbcWarehouseOperations;
        this.auditLogService = auditLogService;
    }

    public WarehouseService(WarehouseRepository warehouseRepository) {
        this(warehouseRepository, null, null);
    }

    public WarehouseResponse createWarehouse(UUID organizationId, CreateWarehouseRequest request) {
        return createWarehouse(organizationId, null, request);
    }

    public WarehouseResponse createWarehouse(UUID organizationId, UUID actorUserId, CreateWarehouseRequest request) {
        String normalizedCode = Warehouse.normalizeCode(request.code());
        if (warehouseRepository.existsByOrganizationIdAndNormalizedCode(organizationId, normalizedCode)) {
            throw new DuplicateResourceException(
                    "Warehouse with code '" + normalizedCode + "' already exists in organization " + organizationId
            );
        }

        Warehouse warehouse = new Warehouse(
                organizationId,
                request.code(),
                request.name(),
                request.location(),
                request.priority()
        );

        Warehouse saved = warehouseRepository.save(warehouse);
        logLifecycleAudit(organizationId, actorUserId, saved.getId(), AuditAction.WAREHOUSE_CREATED, null, toAuditState(saved));
        return WarehouseResponse.fromDomain(saved);
    }

    @Transactional(readOnly = true)
    public WarehouseResponse getWarehouse(UUID organizationId, UUID warehouseId) {
        Warehouse warehouse = warehouseRepository.findByIdAndOrganizationId(warehouseId, organizationId)
                .orElseThrow(() -> new ResourceNotFoundException("Warehouse not found: " + warehouseId));
        return WarehouseResponse.fromDomain(warehouse);
    }

    @Transactional(readOnly = true)
    public List<WarehouseResponse> listWarehouses(UUID organizationId, String query, boolean activeOnly) {
        List<Warehouse> warehouses = warehouseRepository.searchWarehouses(organizationId, query, activeOnly);
        return warehouses.stream()
                .map(WarehouseResponse::fromDomain)
                .toList();
    }

    public WarehouseResponse updateWarehouse(UUID organizationId, UUID warehouseId, UpdateWarehouseRequest request) {
        return updateWarehouse(organizationId, null, warehouseId, request);
    }

    public WarehouseResponse updateWarehouse(
            UUID organizationId,
            UUID actorUserId,
            UUID warehouseId,
            UpdateWarehouseRequest request
    ) {
        lockWarehouseRow(organizationId, warehouseId);
        Warehouse warehouse = warehouseRepository.findByIdAndOrganizationId(warehouseId, organizationId)
                .orElseThrow(() -> new ResourceNotFoundException("Warehouse not found: " + warehouseId));

        Map<String, Object> beforeState = toAuditState(warehouse);
        warehouse.updateDetails(request.name(), request.location(), request.priority());
        Warehouse saved = warehouseRepository.saveAndFlush(warehouse);
        logLifecycleAudit(organizationId, actorUserId, saved.getId(), AuditAction.WAREHOUSE_UPDATED, beforeState, toAuditState(saved));
        return WarehouseResponse.fromDomain(saved);
    }

    public WarehouseResponse activateWarehouse(UUID organizationId, UUID warehouseId) {
        return activateWarehouse(organizationId, null, warehouseId);
    }

    public WarehouseResponse activateWarehouse(UUID organizationId, UUID actorUserId, UUID warehouseId) {
        lockWarehouseRow(organizationId, warehouseId);
        Warehouse warehouse = warehouseRepository.findByIdAndOrganizationId(warehouseId, organizationId)
                .orElseThrow(() -> new ResourceNotFoundException("Warehouse not found: " + warehouseId));

        Map<String, Object> beforeState = toAuditState(warehouse);
        warehouse.activate();
        Warehouse saved = warehouseRepository.saveAndFlush(warehouse);
        logLifecycleAudit(organizationId, actorUserId, saved.getId(), AuditAction.WAREHOUSE_ACTIVATED, beforeState, toAuditState(saved));
        return WarehouseResponse.fromDomain(saved);
    }

    public WarehouseResponse deactivateWarehouse(UUID organizationId, UUID warehouseId) {
        return deactivateWarehouse(organizationId, null, warehouseId);
    }

    public WarehouseResponse deactivateWarehouse(UUID organizationId, UUID actorUserId, UUID warehouseId) {
        lockWarehouseRow(organizationId, warehouseId);
        Warehouse warehouse = warehouseRepository.findByIdAndOrganizationId(warehouseId, organizationId)
                .orElseThrow(() -> new ResourceNotFoundException("Warehouse not found: " + warehouseId));

        if (jdbcWarehouseOperations != null) {
            JdbcWarehouseOperations.WarehouseStockSummary stock =
                    jdbcWarehouseOperations.lockAndSummarizeStock(organizationId, warehouseId);
            if (stock.hasActiveOrReservedStock()) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("warehouseId", warehouseId.toString());
                details.put("affectedSkuCount", stock.affectedSkuCount());
                details.put("totalOnHand", NumericQuantityValidator.toPlainString(stock.totalOnHand()));
                details.put("totalReserved", NumericQuantityValidator.toPlainString(stock.totalReserved()));
                throw new ResourceConflictException(
                        "WAREHOUSE_HAS_ACTIVE_STOCK",
                        "Cannot deactivate warehouse with active on-hand or reserved stock.",
                        details
                );
            }
        }

        Map<String, Object> beforeState = toAuditState(warehouse);
        warehouse.deactivate();
        Warehouse saved = warehouseRepository.saveAndFlush(warehouse);
        logLifecycleAudit(organizationId, actorUserId, saved.getId(), AuditAction.WAREHOUSE_DEACTIVATED, beforeState, toAuditState(saved));
        return WarehouseResponse.fromDomain(saved);
    }

    private void lockWarehouseRow(UUID organizationId, UUID warehouseId) {
        if (jdbcWarehouseOperations != null && !jdbcWarehouseOperations.lockWarehouseForUpdate(organizationId, warehouseId)) {
            throw new ResourceNotFoundException("Warehouse not found: " + warehouseId);
        }
    }

    private void logLifecycleAudit(
            UUID organizationId,
            UUID actorUserId,
            UUID warehouseId,
            String action,
            Map<String, Object> beforeState,
            Map<String, Object> afterState
    ) {
        if (auditLogService == null) {
            return;
        }
        Map<String, Object> metadata = Map.of("warehouseId", warehouseId.toString());
        auditLogService.logWarehouseLifecycleEvent(organizationId, actorUserId, warehouseId, action, beforeState, afterState, metadata);
    }

    private Map<String, Object> toAuditState(Warehouse warehouse) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("code", warehouse.getNormalizedCode());
        state.put("name", warehouse.getName());
        state.put("location", warehouse.getLocation());
        state.put("priority", warehouse.getPriority());
        state.put("active", warehouse.isActive());
        return state;
    }
}
