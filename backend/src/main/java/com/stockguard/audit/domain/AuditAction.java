package com.stockguard.audit.domain;

/**
 * Standardized audit action constants for the STOCKGUARD platform.
 */
public final class AuditAction {

    // Inventory Domain
    public static final String STOCK_ADJUSTED = "STOCK_ADJUSTED";
    public static final String OPENING_BALANCE_RECORDED = "OPENING_BALANCE_RECORDED";
    public static final String STOCK_RECEIVED = "STOCK_RECEIVED";
    public static final String TRANSFER_COMPLETED = "TRANSFER_COMPLETED";

    // Order Domain
    public static final String ORDER_CREATED = "ORDER_CREATED";
    public static final String ORDER_CONFIRMED = "ORDER_CONFIRMED";
    public static final String ORDER_CANCELLED = "ORDER_CANCELLED";
    public static final String ORDER_FULFILLED = "ORDER_FULFILLED";

    // Reservation Domain
    public static final String RESERVATION_CREATED = "RESERVATION_CREATED";
    public static final String RESERVATION_RELEASED = "RESERVATION_RELEASED";
    public static final String RESERVATION_EXPIRED = "RESERVATION_EXPIRED";
    public static final String RESERVATION_CONSUMED = "RESERVATION_CONSUMED";

    // Catalog Domain
    public static final String PRODUCT_CREATED = "PRODUCT_CREATED";
    public static final String PRODUCT_UPDATED = "PRODUCT_UPDATED";
    public static final String PRODUCT_ACTIVATED = "PRODUCT_ACTIVATED";
    public static final String PRODUCT_DEACTIVATED = "PRODUCT_DEACTIVATED";

    // Warehouse Domain
    public static final String WAREHOUSE_CREATED = "WAREHOUSE_CREATED";
    public static final String WAREHOUSE_UPDATED = "WAREHOUSE_UPDATED";
    public static final String WAREHOUSE_ACTIVATED = "WAREHOUSE_ACTIVATED";
    public static final String WAREHOUSE_DEACTIVATED = "WAREHOUSE_DEACTIVATED";

    // Organization & Membership Domain
    public static final String ORGANIZATION_SETTINGS_UPDATED = "ORGANIZATION_SETTINGS_UPDATED";
    public static final String MEMBERSHIP_CREATED = "MEMBERSHIP_CREATED";
    public static final String MEMBERSHIP_ROLE_UPDATED = "MEMBERSHIP_ROLE_UPDATED";
    public static final String MEMBERSHIP_DEACTIVATED = "MEMBERSHIP_DEACTIVATED";

    // Security & Session Domain
    public static final String SESSION_REVOKED = "SESSION_REVOKED";
    public static final String REFRESH_TOKEN_REPLAY_DETECTED = "REFRESH_TOKEN_REPLAY_DETECTED";
    public static final String ORGANIZATION_SWITCHED = "ORGANIZATION_SWITCHED";
    public static final String ACCESS_DENIED = "ACCESS_DENIED";

    // Operational Reconciliation Domain
    public static final String RECONCILIATION_TRIGGERED = "RECONCILIATION_TRIGGERED";
    public static final String RECONCILIATION_DISCREPANCY_DETECTED = "RECONCILIATION_DISCREPANCY_DETECTED";
    public static final String RECONCILIATION_COMPLETED = "RECONCILIATION_COMPLETED";
    public static final String DISCREPANCY_ACKNOWLEDGED = "DISCREPANCY_ACKNOWLEDGED";
    public static final String DISCREPANCY_ASSIGNED = "DISCREPANCY_ASSIGNED";
    public static final String DISCREPANCY_UNASSIGNED = "DISCREPANCY_UNASSIGNED";
    public static final String DISCREPANCY_RESOLVED = "DISCREPANCY_RESOLVED";
    public static final String DISCREPANCY_REJECTED = "DISCREPANCY_REJECTED";

    private AuditAction() {
    }
}
