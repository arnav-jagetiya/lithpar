package com.stockguard.order.domain;

/**
 * Permitted order lifecycle status matching check constraint {@code chk_orders_status}.
 * Active order lifecycle uses the 5 canonical states ({@code PENDING}, {@code CONFIRMED},
 * {@code FULFILLED}, {@code CANCELLED}, {@code EXPIRED}); {@code FULFILLING} is retired.
 */
public enum OrderStatus {
    PENDING,
    CONFIRMED,
    @Deprecated(forRemoval = false)
    FULFILLING,
    FULFILLED,
    CANCELLED,
    EXPIRED
}
