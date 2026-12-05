package com.stockguard.product.service;

import com.stockguard.audit.domain.AuditAction;
import com.stockguard.audit.service.AuditLogService;
import com.stockguard.product.domain.Product;
import com.stockguard.product.dto.CreateProductRequest;
import com.stockguard.product.dto.ProductResponse;
import com.stockguard.product.dto.UpdateProductRequest;
import com.stockguard.product.repository.JdbcProductOperations;
import com.stockguard.product.repository.ProductRepository;
import com.stockguard.shared.exception.DuplicateResourceException;
import com.stockguard.shared.exception.ResourceConflictException;
import com.stockguard.shared.exception.ResourceNotFoundException;
import com.stockguard.shared.validation.NumericQuantityValidator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
@Profile("!test")
@Transactional
public class ProductService {

    private final ProductRepository productRepository;
    private final JdbcProductOperations jdbcProductOperations;
    private final AuditLogService auditLogService;

    @Autowired
    public ProductService(
            ProductRepository productRepository,
            JdbcProductOperations jdbcProductOperations,
            AuditLogService auditLogService
    ) {
        this.productRepository = productRepository;
        this.jdbcProductOperations = jdbcProductOperations;
        this.auditLogService = auditLogService;
    }

    public ProductService(ProductRepository productRepository) {
        this(productRepository, null, null);
    }

    public ProductResponse createProduct(UUID organizationId, CreateProductRequest request) {
        return createProduct(organizationId, null, request);
    }

    public ProductResponse createProduct(UUID organizationId, UUID actorUserId, CreateProductRequest request) {
        String normalizedSku = Product.normalizeSku(request.sku());
        if (productRepository.existsByOrganizationIdAndNormalizedSku(organizationId, normalizedSku)) {
            throw new DuplicateResourceException(
                    "Product with SKU '" + normalizedSku + "' already exists in organization " + organizationId
            );
        }

        String baseUom = Product.normalizeAndValidateBaseUom(request.baseUom());
        boolean allowFractional = Boolean.TRUE.equals(request.allowFractional());
        BigDecimal reorderThreshold = Product.validateReorderThreshold(request.reorderThreshold(), allowFractional);

        Product product = new Product(
                organizationId,
                request.sku(),
                request.name(),
                request.description(),
                baseUom,
                allowFractional,
                reorderThreshold
        );

        Product saved = productRepository.save(product);
        logLifecycleAudit(organizationId, actorUserId, saved.getId(), AuditAction.PRODUCT_CREATED, null, toAuditState(saved));
        return ProductResponse.fromDomain(saved, false);
    }

    @Transactional(readOnly = true)
    public ProductResponse getProduct(UUID organizationId, UUID productId) {
        Product product = productRepository.findByIdAndOrganizationId(productId, organizationId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + productId));
        boolean hasUsageHistory = jdbcProductOperations != null
                && jdbcProductOperations.hasUsageHistory(organizationId, product.getId());
        return ProductResponse.fromDomain(product, hasUsageHistory);
    }

    @Transactional(readOnly = true)
    public List<ProductResponse> listProducts(UUID organizationId, String query, boolean activeOnly) {
        List<Product> products = productRepository.searchProducts(organizationId, query, activeOnly);
        if (products.isEmpty()) {
            return Collections.emptyList();
        }
        Set<UUID> usedProductIds = jdbcProductOperations != null
                ? jdbcProductOperations.findProductIdsWithUsageHistory(
                        organizationId,
                        products.stream().map(Product::getId).toList()
                )
                : Collections.emptySet();
        return products.stream()
                .map(p -> ProductResponse.fromDomain(p, usedProductIds.contains(p.getId())))
                .toList();
    }

    public ProductResponse updateProduct(UUID organizationId, UUID productId, UpdateProductRequest request) {
        return updateProduct(organizationId, null, productId, request);
    }

    public ProductResponse updateProduct(
            UUID organizationId,
            UUID actorUserId,
            UUID productId,
            UpdateProductRequest request
    ) {
        lockProductRow(organizationId, productId);
        Product product = productRepository.findByIdAndOrganizationId(productId, organizationId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + productId));

        Map<String, Object> beforeState = toAuditState(product);

        String targetBaseUom = request.baseUom() != null
                ? Product.normalizeAndValidateBaseUom(request.baseUom())
                : product.getBaseUom();
        boolean targetAllowFractional = request.allowFractional() != null
                ? request.allowFractional()
                : product.isAllowFractional();
        BigDecimal targetReorderThreshold = request.reorderThreshold() != null
                ? request.reorderThreshold()
                : product.getReorderThreshold();

        boolean uomOrFractionalChanged = !product.getBaseUom().equals(targetBaseUom)
                || product.isAllowFractional() != targetAllowFractional;

        boolean used = jdbcProductOperations != null && jdbcProductOperations.hasUsageHistory(organizationId, productId);
        if (uomOrFractionalChanged && used) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("productId", productId.toString());
            details.put("currentBaseUom", product.getBaseUom());
            details.put("requestedBaseUom", targetBaseUom);
            details.put("currentAllowFractional", product.isAllowFractional());
            details.put("requestedAllowFractional", targetAllowFractional);
            throw new ResourceConflictException(
                    "PRODUCT_UOM_IMMUTABLE",
                    "Cannot change baseUom or allowFractional after product history exists.",
                    details
            );
        }

        product.updateDetails(
                request.name(),
                request.description(),
                targetBaseUom,
                targetAllowFractional,
                targetReorderThreshold
        );
        Product saved = productRepository.saveAndFlush(product);
        logLifecycleAudit(organizationId, actorUserId, saved.getId(), AuditAction.PRODUCT_UPDATED, beforeState, toAuditState(saved));
        return ProductResponse.fromDomain(saved, used);
    }

    public ProductResponse activateProduct(UUID organizationId, UUID productId) {
        return activateProduct(organizationId, null, productId);
    }

    public ProductResponse activateProduct(UUID organizationId, UUID actorUserId, UUID productId) {
        lockProductRow(organizationId, productId);
        Product product = productRepository.findByIdAndOrganizationId(productId, organizationId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + productId));

        Map<String, Object> beforeState = toAuditState(product);
        product.activate();
        Product saved = productRepository.saveAndFlush(product);
        logLifecycleAudit(organizationId, actorUserId, saved.getId(), AuditAction.PRODUCT_ACTIVATED, beforeState, toAuditState(saved));
        boolean used = jdbcProductOperations != null && jdbcProductOperations.hasUsageHistory(organizationId, saved.getId());
        return ProductResponse.fromDomain(saved, used);
    }

    public ProductResponse deactivateProduct(UUID organizationId, UUID productId) {
        return deactivateProduct(organizationId, null, productId);
    }

    public ProductResponse deactivateProduct(UUID organizationId, UUID actorUserId, UUID productId) {
        lockProductRow(organizationId, productId);
        Product product = productRepository.findByIdAndOrganizationId(productId, organizationId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + productId));

        boolean used = false;
        if (jdbcProductOperations != null) {
            JdbcProductOperations.ProductStockSummary stock =
                    jdbcProductOperations.lockAndSummarizeStock(organizationId, productId);
            if (stock.hasActiveOrReservedStock()) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("productId", productId.toString());
                details.put("totalOnHand", NumericQuantityValidator.toPlainString(stock.totalOnHand()));
                details.put("totalReserved", NumericQuantityValidator.toPlainString(stock.totalReserved()));
                throw new ResourceConflictException(
                        "PRODUCT_HAS_ACTIVE_STOCK",
                        "Cannot deactivate product with active on-hand or reserved stock.",
                        details
                );
            }

            List<UUID> pendingOrderIds = jdbcProductOperations.findPendingOrderIdsForProduct(organizationId, productId);
            if (!pendingOrderIds.isEmpty()) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("productId", productId.toString());
                details.put("blockingOrderCount", pendingOrderIds.size());
                details.put("blockingOrderIds", pendingOrderIds.stream().map(UUID::toString).toList());
                throw new ResourceConflictException(
                        "PRODUCT_HAS_PENDING_ORDERS",
                        "Cannot deactivate product referenced by pending order(s).",
                        details
                );
            }
            used = jdbcProductOperations.hasUsageHistory(organizationId, productId);
        }

        Map<String, Object> beforeState = toAuditState(product);
        product.deactivate();
        Product saved = productRepository.saveAndFlush(product);
        logLifecycleAudit(organizationId, actorUserId, saved.getId(), AuditAction.PRODUCT_DEACTIVATED, beforeState, toAuditState(saved));
        return ProductResponse.fromDomain(saved, used);
    }

    private void lockProductRow(UUID organizationId, UUID productId) {
        if (jdbcProductOperations != null && !jdbcProductOperations.lockProductForUpdate(organizationId, productId)) {
            throw new ResourceNotFoundException("Product not found: " + productId);
        }
    }

    private void logLifecycleAudit(
            UUID organizationId,
            UUID actorUserId,
            UUID productId,
            String action,
            Map<String, Object> beforeState,
            Map<String, Object> afterState
    ) {
        if (auditLogService == null) {
            return;
        }
        Map<String, Object> metadata = Map.of("productId", productId.toString());
        auditLogService.logProductLifecycleEvent(organizationId, actorUserId, productId, action, beforeState, afterState, metadata);
    }

    private Map<String, Object> toAuditState(Product product) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("sku", product.getNormalizedSku());
        state.put("name", product.getName());
        state.put("baseUom", product.getBaseUom());
        state.put("allowFractional", product.isAllowFractional());
        state.put("reorderThreshold", NumericQuantityValidator.toPlainString(product.getReorderThreshold()));
        state.put("active", product.isActive());
        return state;
    }
}
