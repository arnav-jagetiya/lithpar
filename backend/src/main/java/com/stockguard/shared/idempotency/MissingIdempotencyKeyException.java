package com.stockguard.shared.idempotency;

/**
 * Thrown when a mandatory {@code Idempotency-Key} header is missing, blank,
 * or outside the approved 16..128 character bounds (HTTP 400 Bad Request).
 */
public class MissingIdempotencyKeyException extends RuntimeException {

    public MissingIdempotencyKeyException(String message) {
        super(message);
    }
}
