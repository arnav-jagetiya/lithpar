package com.stockguard.order.controller;

import com.stockguard.order.domain.OrderStatus;
import com.stockguard.order.dto.CreateOrderRequest;
import com.stockguard.order.dto.OrderDetailResponse;
import com.stockguard.order.dto.OrderResponse;
import com.stockguard.order.service.OrderService;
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

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Orders", description = "Customer order pipeline and lifecycle state transitions")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('order:create')")
    @Operation(summary = "Create customer order with immutable UOM snapshots", responses = {
            @ApiResponse(responseCode = "201", description = "Order created in PENDING state",
                    content = @Content(schema = @Schema(implementation = OrderDetailResponse.class)))
    })
    public ResponseEntity<?> createOrder(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request,
            HttpServletRequest httpRequest
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        return orderService.createOrderOutcome(
                context.organizationId(),
                context.userId(),
                request,
                idempotencyKey
        ).toResponseEntity(httpRequest.getRequestURI());
    }

    @GetMapping
    @PreAuthorize("hasAuthority('order:view')")
    public ResponseEntity<List<OrderResponse>> listOrders(
            @RequestParam(name = "status", required = false) OrderStatus status,
            @RequestParam(name = "limit", required = false, defaultValue = "50") int limit
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        List<OrderResponse> orders = orderService.listOrders(
                context.organizationId(),
                status,
                limit
        );
        return ResponseEntity.ok(orders);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('order:view')")
    public ResponseEntity<OrderDetailResponse> getOrder(
            @PathVariable UUID id
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        OrderDetailResponse order = orderService.getOrder(
                context.organizationId(),
                id
        );
        return ResponseEntity.ok(order);
    }

    @PostMapping("/{orderId}/confirm")
    @PreAuthorize("hasAuthority('order:confirm')")
    @Operation(summary = "Confirm order and lock reservation for fulfillment", responses = {
            @ApiResponse(responseCode = "200", description = "Order confirmed",
                    content = @Content(schema = @Schema(implementation = OrderDetailResponse.class)))
    })
    public ResponseEntity<?> confirmOrder(
            @PathVariable UUID orderId,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest httpRequest
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        return orderService.confirmOrderOutcome(
                context.organizationId(),
                context.userId(),
                orderId,
                idempotencyKey
        ).toResponseEntity(httpRequest.getRequestURI());
    }

    @PostMapping("/{orderId}/cancel")
    @PreAuthorize("hasAuthority('order:cancel')")
    @Operation(summary = "Cancel order and release active reservation", responses = {
            @ApiResponse(responseCode = "200", description = "Order cancelled",
                    content = @Content(schema = @Schema(implementation = OrderDetailResponse.class)))
    })
    public ResponseEntity<?> cancelOrder(
            @PathVariable UUID orderId,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest httpRequest
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        return orderService.cancelOrderOutcome(
                context.organizationId(),
                context.userId(),
                orderId,
                idempotencyKey
        ).toResponseEntity(httpRequest.getRequestURI());
    }

    @PostMapping("/{orderId}/fulfill")
    @PreAuthorize("hasAuthority('order:fulfill')")
    @Operation(summary = "Fulfill confirmed order and deduct reserved stock", responses = {
            @ApiResponse(responseCode = "200", description = "Order fulfilled and stock deducted",
                    content = @Content(schema = @Schema(implementation = OrderDetailResponse.class)))
    })
    public ResponseEntity<?> fulfillOrder(
            @PathVariable UUID orderId,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest httpRequest
    ) {
        OrganizationContext context = OrganizationContextHolder.requireContext();
        return orderService.fulfillOrderOutcome(
                context.organizationId(),
                context.userId(),
                orderId,
                idempotencyKey
        ).toResponseEntity(httpRequest.getRequestURI());
    }
}
