package com.stockguard.product.domain;

import com.stockguard.shared.exception.InvalidOperationException;
import com.stockguard.shared.validation.NumericQuantityValidator;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Product domain entity mapped to the PostgreSQL {@code products} table.
 */
@Entity
@Table(name = "products")
public class Product {

    public static final String DEFAULT_BASE_UOM = "UNIT";
    public static final Set<String> ALLOWED_BASE_UOMS = Set.of(
            "UNIT", "PCS", "BOX", "CARTON", "CASE", "PACK", "KG", "G", "L", "ML", "M"
    );

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private UUID id;

    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Column(name = "sku", nullable = false, length = 100, updatable = false)
    private String sku;

    @Column(name = "normalized_sku", nullable = false, length = 100, updatable = false)
    private String normalizedSku;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Column(name = "base_uom", nullable = false, length = 20)
    private String baseUom = DEFAULT_BASE_UOM;

    @Column(name = "allow_fractional", nullable = false)
    private boolean allowFractional = false;

    @Column(name = "reorder_threshold", nullable = false, precision = 19, scale = 4)
    private BigDecimal reorderThreshold = BigDecimal.ZERO;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected Product() {
        // JPA requirement
    }

    public Product(UUID organizationId, String sku, String name, String description) {
        this(organizationId, sku, name, description, DEFAULT_BASE_UOM, false, BigDecimal.ZERO);
    }

    public Product(
            UUID organizationId,
            String sku,
            String name,
            String description,
            String baseUom,
            boolean allowFractional,
            BigDecimal reorderThreshold
    ) {
        this.organizationId = Objects.requireNonNull(organizationId, "organizationId must not be null");
        this.sku = validateSku(sku);
        this.normalizedSku = normalizeSku(sku);
        this.name = validateName(name);
        this.description = description;
        this.baseUom = normalizeAndValidateBaseUom(baseUom);
        this.allowFractional = allowFractional;
        this.reorderThreshold = validateReorderThreshold(reorderThreshold, this.allowFractional);
        this.active = true;
        this.createdAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    public static String normalizeAndValidateBaseUom(String rawBaseUom) {
        if (rawBaseUom == null || rawBaseUom.isBlank()) {
            return DEFAULT_BASE_UOM;
        }
        String normalized = rawBaseUom.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_BASE_UOMS.contains(normalized)) {
            throw new InvalidOperationException(
                    "Unsupported baseUom '" + rawBaseUom + "'. Allowed values: " + ALLOWED_BASE_UOMS
            );
        }
        return normalized;
    }

    public static BigDecimal validateReorderThreshold(BigDecimal threshold, boolean allowFractional) {
        if (threshold == null) {
            return BigDecimal.ZERO;
        }
        return NumericQuantityValidator.validateNonNegative(threshold, "reorderThreshold", allowFractional);
    }

    public static String normalizeSku(String rawSku) {
        if (rawSku == null || rawSku.trim().isEmpty()) {
            throw new IllegalArgumentException("SKU must not be blank");
        }
        return rawSku.trim().toUpperCase(Locale.ROOT);
    }

    private static String validateSku(String rawSku) {
        if (rawSku == null || rawSku.trim().isEmpty()) {
            throw new IllegalArgumentException("SKU must not be blank");
        }
        String trimmed = rawSku.trim();
        if (trimmed.length() > 100) {
            throw new IllegalArgumentException("SKU must not exceed 100 characters");
        }
        return trimmed;
    }

    private static String validateName(String rawName) {
        if (rawName == null || rawName.trim().isEmpty()) {
            throw new IllegalArgumentException("Product name must not be blank");
        }
        String trimmed = rawName.trim();
        if (trimmed.length() > 255) {
            throw new IllegalArgumentException("Product name must not exceed 255 characters");
        }
        return trimmed;
    }

    public void updateDetails(String newName, String newDescription) {
        updateDetails(newName, newDescription, this.baseUom, this.allowFractional, this.reorderThreshold);
    }

    public void updateDetails(
            String newName,
            String newDescription,
            String newBaseUom,
            boolean newAllowFractional,
            BigDecimal newReorderThreshold
    ) {
        this.name = validateName(newName);
        this.description = newDescription;
        this.baseUom = normalizeAndValidateBaseUom(newBaseUom);
        this.allowFractional = newAllowFractional;
        this.reorderThreshold = validateReorderThreshold(newReorderThreshold, newAllowFractional);
        this.updatedAt = Instant.now();
    }

    public void deactivate() {
        this.active = false;
        this.updatedAt = Instant.now();
    }

    public void activate() {
        this.active = true;
        this.updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public String getSku() {
        return sku;
    }

    public String getNormalizedSku() {
        return normalizedSku;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public String getBaseUom() {
        return baseUom;
    }

    public boolean isAllowFractional() {
        return allowFractional;
    }

    public BigDecimal getReorderThreshold() {
        return NumericQuantityValidator.normalize(reorderThreshold);
    }

    public boolean isActive() {
        return active;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
