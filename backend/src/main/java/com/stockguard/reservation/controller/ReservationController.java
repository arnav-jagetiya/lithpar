package com.stockguard.reservation.controller;

import com.stockguard.reservation.dto.CreateReservationRequest;
import com.stockguard.reservation.dto.ReservationResponse;
import com.stockguard.reservation.service.ReservationService;
import com.stockguard.security.context.OrganizationContext;
import com.stockguard.security.context.OrganizationContextHolder;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@Tag(name = "Reservations", description = "Priority-ordered warehouse inventory holds, manual release, and re-reservation")
public class ReservationController {

    private final ReservationService reservationService;

    public ReservationController(ReservationService reservationService) {
        this.reservationService = reservationService;
    }

    @PostMapping("/api/reservations")
    @PreAuthorize("hasAuthority('reservation:create')")
    @Operation(summary = "Create reservation for an order", responses = {
            @ApiResponse(responseCode = "200", description = "Active stock reservation created",
                    content = @Content(schema = @Schema(implementation = ReservationResponse.class)))
    })
    public ResponseEntity<?> createReservation(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateReservationRequest request,
            HttpServletRequest httpRequest
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        return reservationService.createReservationOutcome(
                context.organizationId(),
                context.userId(),
                request.orderId(),
                idempotencyKey
        ).toResponseEntity(httpRequest.getRequestURI());
    }

    @PostMapping("/api/orders/{orderId}/reserve")
    @PreAuthorize("hasAuthority('reservation:create')")
    @Operation(summary = "Allocate active stock reservation for orderId", responses = {
            @ApiResponse(responseCode = "200", description = "Active stock reservation created",
                    content = @Content(schema = @Schema(implementation = ReservationResponse.class)))
    })
    public ResponseEntity<?> reserveOrder(
            @PathVariable UUID orderId,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest httpRequest
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        return reservationService.createReservationOutcome(
                context.organizationId(),
                context.userId(),
                orderId,
                idempotencyKey
        ).toResponseEntity(httpRequest.getRequestURI());
    }

    @PostMapping("/api/reservations/{id}/release")
    @PreAuthorize("hasAuthority('reservation:release')")
    @Operation(summary = "Release active reservation by reservation ID", responses = {
            @ApiResponse(responseCode = "200", description = "Reservation released and units returned to ATP",
                    content = @Content(schema = @Schema(implementation = ReservationResponse.class)))
    })
    public ResponseEntity<?> releaseReservation(
            @PathVariable UUID id,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest httpRequest
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        return reservationService.releaseReservationOutcome(
                context.organizationId(),
                context.userId(),
                id,
                idempotencyKey
        ).toResponseEntity(httpRequest.getRequestURI());
    }

    @PostMapping("/api/orders/{orderId}/release")
    @PreAuthorize("hasAuthority('reservation:release')")
    @Operation(summary = "Release active reservation by order ID", responses = {
            @ApiResponse(responseCode = "200", description = "Order reservation released and units returned to ATP",
                    content = @Content(schema = @Schema(implementation = ReservationResponse.class)))
    })
    public ResponseEntity<?> releaseReservationForOrder(
            @PathVariable UUID orderId,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest httpRequest
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        return reservationService.releaseReservationForOrderOutcome(
                context.organizationId(),
                context.userId(),
                orderId,
                idempotencyKey
        ).toResponseEntity(httpRequest.getRequestURI());
    }

    @GetMapping("/api/reservations/{id}")
    @PreAuthorize("hasAuthority('reservation:view')")
    public ResponseEntity<ReservationResponse> getReservation(
            @PathVariable UUID id
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        ReservationResponse response = reservationService.getReservation(
                context.organizationId(),
                id
        );
        return ResponseEntity.ok(response);
    }

    @GetMapping("/api/orders/{orderId}/reservation")
    @PreAuthorize("hasAuthority('reservation:view')")
    public ResponseEntity<ReservationResponse> getReservationByOrderId(
            @PathVariable UUID orderId
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        ReservationResponse response = reservationService.getReservationByOrderId(
                context.organizationId(),
                orderId
        );
        return ResponseEntity.ok(response);
    }
}
