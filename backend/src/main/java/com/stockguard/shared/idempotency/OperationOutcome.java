package com.stockguard.shared.idempotency;

import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Sealed execution result for single-transaction idempotent commands per Blueprint §5.1 / ADR-007.
 * <p>
 * Allows business rejections (4xx) to return cleanly without throwing across Spring
 * {@code @Transactional} proxies, keeping {@code rollbackOnly == false} so
 * {@code idempotency_records} commits the deterministic failure atomically with zero domain mutations.
 */
public sealed interface OperationOutcome<T> permits OperationOutcome.Success, OperationOutcome.Rejected {

    int httpStatus();

    UUID resourceId();

    static <T> OperationOutcome<T> ok(T body, UUID resourceId) {
        return new Success<>(HttpStatus.OK.value(), body, resourceId);
    }

    static <T> OperationOutcome<T> created(T body, UUID resourceId) {
        return new Success<>(HttpStatus.CREATED.value(), body, resourceId);
    }

    static <T> OperationOutcome<T> success(int httpStatus, T body, UUID resourceId) {
        return new Success<>(httpStatus, body, resourceId);
    }

    static <T> OperationOutcome<T> rejected(HttpStatus status, String errorCode, String message) {
        return rejected(status, errorCode, message, null, Collections.emptyMap());
    }

    static <T> OperationOutcome<T> rejected(
            HttpStatus status,
            String errorCode,
            String message,
            UUID resourceId,
            Map<String, Object> details
    ) {
        Objects.requireNonNull(status, "status must not be null");
        if (!status.is4xxClientError()) {
            throw new IllegalArgumentException("Deterministic rejection must be an HTTP 4xx status, got: " + status);
        }
        return new Rejected<>(
                status.value(),
                errorCode,
                status.getReasonPhrase(),
                message,
                resourceId,
                details != null ? Collections.unmodifiableMap(new LinkedHashMap<>(details)) : Collections.emptyMap()
        );
    }

    record Success<T>(int httpStatus, T body, UUID resourceId) implements OperationOutcome<T> {
        public Success {
            if (httpStatus < 200 || httpStatus >= 300) {
                throw new IllegalArgumentException("Success outcome requires HTTP 2xx status, got: " + httpStatus);
            }
            Objects.requireNonNull(body, "Success outcome body must not be null");
        }
    }

    record Rejected<T>(
            int httpStatus,
            String errorCode,
            String errorTitle,
            String message,
            UUID resourceId,
            Map<String, Object> details
    ) implements OperationOutcome<T> {
        public Rejected {
            if (httpStatus < 400 || httpStatus >= 500) {
                throw new IllegalArgumentException("Rejected outcome requires HTTP 4xx status, got: " + httpStatus);
            }
            if (errorCode == null || errorCode.isBlank()) {
                throw new IllegalArgumentException("errorCode must not be blank");
            }
            details = details != null ? Collections.unmodifiableMap(new LinkedHashMap<>(details)) : Collections.emptyMap();
        }

        public Map<String, Object> toErrorBody() {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("timestamp", Instant.now().toString());
            body.put("status", httpStatus);
            body.put("error", errorTitle);
            body.put("code", errorCode);
            body.put("message", message);
            if (resourceId != null) {
                body.put("resourceId", resourceId.toString());
            }
            if (!details.isEmpty()) {
                body.put("details", details);
            }
            return Collections.unmodifiableMap(body);
        }
    }
}
