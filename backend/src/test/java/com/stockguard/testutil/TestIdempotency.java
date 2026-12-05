package com.stockguard.testutil;

import java.util.UUID;

/**
 * Generates deterministic-length (36+ char) idempotency keys for integration and controller tests.
 */
public final class TestIdempotency {

    private TestIdempotency() {
    }

    public static String nextKey() {
        return "test-idem-" + UUID.randomUUID();
    }

    public static String keyFor(String prefix) {
        String sanitized = (prefix == null || prefix.isBlank()) ? "test" : prefix.trim();
        String candidate = sanitized + "-" + UUID.randomUUID();
        return candidate.length() >= 16 ? candidate : "test-" + candidate;
    }
}
