package com.stockguard.inventory.domain;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Inventory balance entity mapped to the PostgreSQL {@code inventory_balances} table.
 * <p>
 * Stores physical {@code on_hand} and committed {@code reserved}.
 * Available stock is strictly derived: {@code available = on_hand - reserved}.
 */
@Entity
@Table(name = "inventory_balances")
public class InventoryBalance {

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private UUID id;

    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Column(name = "product_id", nullable = false, updatable = false)
    private UUID productId;

    @Column(name = "warehouse_id", nullable = false, updatable = false)
    private UUID warehouseId;

    @Column(name = "on_hand", nullable = false, precision = 19, scale = 4)
    private BigDecimal onHand = BigDecimal.ZERO;

    @Column(name = "reserved", nullable = false, precision = 19, scale = 4)
    private BigDecimal reserved = BigDecimal.ZERO;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected InventoryBalance() {
        // JPA requirement
    }

    public InventoryBalance(UUID organizationId, UUID productId, UUID warehouseId, long onHand, long reserved) {
        this(organizationId, productId, warehouseId, BigDecimal.valueOf(onHand), BigDecimal.valueOf(reserved));
    }

    public InventoryBalance(
            UUID organizationId,
            UUID productId,
            UUID warehouseId,
            BigDecimal onHand,
            BigDecimal reserved
    ) {
        this.organizationId = Objects.requireNonNull(organizationId, "organizationId must not be null");
        this.productId = Objects.requireNonNull(productId, "productId must not be null");
        this.warehouseId = Objects.requireNonNull(warehouseId, "warehouseId must not be null");
        this.onHand = Objects.requireNonNull(onHand, "onHand must not be null");
        this.reserved = Objects.requireNonNull(reserved, "reserved must not be null");
        this.updatedAt = Instant.now();
        validateInvariants();
    }

    public void applyDelta(long onHandDelta, long reservedDelta) {
        applyDelta(BigDecimal.valueOf(onHandDelta), BigDecimal.valueOf(reservedDelta));
    }

    public void applyDelta(BigDecimal onHandDelta, BigDecimal reservedDelta) {
        this.onHand = this.onHand.add(Objects.requireNonNull(onHandDelta, "onHandDelta must not be null"));
        this.reserved = this.reserved.add(Objects.requireNonNull(reservedDelta, "reservedDelta must not be null"));
        this.updatedAt = Instant.now();
        validateInvariants();
    }

    public void validateInvariants() {
        if (this.onHand.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalStateException("on_hand cannot be negative: " + this.onHand);
        }
        if (this.reserved.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalStateException("reserved cannot be negative: " + this.reserved);
        }
        if (this.reserved.compareTo(this.onHand) > 0) {
            throw new IllegalStateException(
                    "reserved (" + this.reserved + ") cannot exceed on_hand (" + this.onHand + ")"
            );
        }
    }

    public long getAvailable() {
        return getAvailableDecimal().longValueExact();
    }

    public BigDecimal getAvailableDecimal() {
        return this.onHand.subtract(this.reserved);
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public UUID getProductId() {
        return productId;
    }

    public UUID getWarehouseId() {
        return warehouseId;
    }

    public long getOnHand() {
        return onHand.longValueExact();
    }

    public long getReserved() {
        return reserved.longValueExact();
    }

    public BigDecimal getOnHandDecimal() {
        return onHand;
    }

    public BigDecimal getReservedDecimal() {
        return reserved;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
