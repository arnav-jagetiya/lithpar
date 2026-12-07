package com.stockguard.inventory.repository;

import com.stockguard.inventory.domain.InventoryBalance;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface InventoryBalanceRepository extends JpaRepository<InventoryBalance, UUID> {

    Optional<InventoryBalance> findByOrganizationIdAndProductIdAndWarehouseId(
            UUID organizationId,
            UUID productId,
            UUID warehouseId
    );

    @Query("""
            SELECT b FROM InventoryBalance b
            WHERE b.organizationId = :organizationId
            ORDER BY b.warehouseId ASC, b.productId ASC
            """)
    List<InventoryBalance> findAllByOrganizationId(@Param("organizationId") UUID organizationId);

    @Query("""
            SELECT b FROM InventoryBalance b
            WHERE b.organizationId = :organizationId AND b.productId = :productId
            ORDER BY b.warehouseId ASC, b.productId ASC
            """)
    List<InventoryBalance> findAllByOrganizationIdAndProductId(
            @Param("organizationId") UUID organizationId,
            @Param("productId") UUID productId
    );

    @Query("""
            SELECT b FROM InventoryBalance b
            WHERE b.organizationId = :organizationId AND b.warehouseId = :warehouseId
            ORDER BY b.warehouseId ASC, b.productId ASC
            """)
    List<InventoryBalance> findAllByOrganizationIdAndWarehouseId(
            @Param("organizationId") UUID organizationId,
            @Param("warehouseId") UUID warehouseId
    );
}
