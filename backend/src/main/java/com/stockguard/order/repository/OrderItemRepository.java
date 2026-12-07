package com.stockguard.order.repository;

import com.stockguard.order.domain.OrderItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface OrderItemRepository extends JpaRepository<OrderItem, UUID> {

    List<OrderItem> findAllByOrganizationIdAndOrderIdOrderByLineNumberAsc(UUID organizationId, UUID orderId);

    int countByOrganizationIdAndOrderId(UUID organizationId, UUID orderId);

    @Query("""
            SELECT oi.orderId, COUNT(oi)
            FROM OrderItem oi
            WHERE oi.organizationId = :organizationId
              AND oi.orderId IN :orderIds
            GROUP BY oi.orderId
            """)
    List<Object[]> countItemsByOrganizationIdAndOrderIds(
            @Param("organizationId") UUID organizationId,
            @Param("orderIds") Collection<UUID> orderIds
    );
}
