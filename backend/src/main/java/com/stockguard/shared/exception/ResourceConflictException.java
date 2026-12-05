package com.stockguard.shared.exception;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Thrown when a state-transition or mutation conflicts with active domain invariants
 * (HTTP {@code 409 Conflict}), optionally carrying machine-readable {@code code} and {@code details}.
 */
public class ResourceConflictException extends RuntimeException {

    private final String code;
    private final Map<String, Object> details;

    public ResourceConflictException(String code, String message) {
        this(code, message, Collections.emptyMap());
    }

    public ResourceConflictException(String code, String message, Map<String, Object> details) {
        super(message);
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("Conflict error code must not be blank");
        }
        this.code = code;
        this.details = details != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(details))
                : Collections.emptyMap();
    }

    public String getCode() {
        return code;
    }

    public Map<String, Object> getDetails() {
        return details;
    }
}
