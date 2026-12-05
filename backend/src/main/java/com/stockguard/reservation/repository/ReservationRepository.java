package com.stockguard.reservation.repository;

import com.stockguard.reservation.domain.Reservation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface ReservationRepository extends JpaRepository<Reservation, UUID> {

    Optional<Reservation> findByIdAndOrganizationId(UUID id, UUID organizationId);

    @Query(value = """
            SELECT * FROM reservations
            WHERE organization_id = :organizationId
              AND order_id = :orderId
            ORDER BY CASE WHEN status = 'ACTIVE' THEN 0 ELSE 1 END, created_at DESC
            LIMIT 1
            """, nativeQuery = true)
    Optional<Reservation> findByOrganizationIdAndOrderId(
            @Param("organizationId") UUID organizationId,
            @Param("orderId") UUID orderId
    );
}
