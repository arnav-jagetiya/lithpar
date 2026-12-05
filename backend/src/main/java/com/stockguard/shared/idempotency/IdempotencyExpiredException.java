package com.stockguard.shared.idempotency;

import java.util.UUID;

/**
 * Thrown when a client replays a matching idempotency key whose full replay window
 * has expired and transitioned to a compact tombstone (HTTP 410 Gone) per ADR-007.
 */
public class IdempotencyExpiredException extends RuntimeException {

    private final String resourceType;
    private final UUID resourceId;

    public IdempotencyExpiredException(String resourceType, UUID resourceId) {
        super("Idempotency replay window expired for scope '" + resourceType + "'; query resource state directly.");
        this.resourceType = resourceType;
        this.resourceId = resourceId;
    }

    public String getResourceType() {
        return resourceType;
    }

    public UUID getResourceId() {
        return resourceId;
    }
}
