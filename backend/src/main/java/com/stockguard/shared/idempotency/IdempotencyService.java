package com.stockguard.shared.idempotency;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * PostgreSQL-backed idempotency service implementing Blueprint §5.1 / §6 and ADR-007.
 * <p>
 * Supports typed {@link OperationOutcome} execution committing both {@code COMPLETED (2xx)}
 * and deterministic {@code COMPLETED (4xx)} payloads cleanly without savepoints, canonical scoped
 * SHA-256 request digest verification, mandatory {@code 16..128}-character keys, and
 * {@code EXPIRED_TOMBSTONE} {@code 410 Gone} handling.
 */
@Service
@Profile("!test")
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);
    private static final String PRINCIPAL_TYPE_USER = "USER";
    private static final int MIN_KEY_LENGTH = 16;
    private static final int MAX_KEY_LENGTH = 128;

    public static final Duration DEFAULT_REPLAY_TTL = Duration.ofDays(7);
    public static final Duration DEFAULT_TOMBSTONE_TTL = Duration.ofDays(365);

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final IdempotencyCanonicalHasher canonicalHasher;

    @Autowired
    public IdempotencyService(
            ObjectProvider<JdbcTemplate> jdbcTemplateProvider,
            ObjectProvider<ObjectMapper> objectMapperProvider
    ) {
        this.jdbcTemplate = jdbcTemplateProvider != null ? jdbcTemplateProvider.getIfAvailable() : null;
        this.objectMapper = objectMapperProvider != null
                ? objectMapperProvider.getIfAvailable(IdempotencyService::createDefaultObjectMapper)
                : createDefaultObjectMapper();
        this.canonicalHasher = new IdempotencyCanonicalHasher(this.objectMapper);
    }

    public IdempotencyService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper != null ? objectMapper : createDefaultObjectMapper();
        this.canonicalHasher = new IdempotencyCanonicalHasher(this.objectMapper);
    }

    public static ObjectMapper createDefaultObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mapper.enable(JsonGenerator.Feature.WRITE_BIGDECIMAL_AS_PLAIN);
        mapper.findAndRegisterModules();
        return mapper;
    }

    public record IdempotentResponse<T>(int statusCode, T body) {}

    public record IdempotentOutcome<T>(
            int statusCode,
            T body,
            Map<String, Object> errorBody,
            UUID resourceId,
            boolean replayed
    ) {
        public boolean isRejected() {
            return statusCode >= 400;
        }

        public ResponseEntity<?> toResponseEntity() {
            return toResponseEntity(null);
        }

        public ResponseEntity<?> toResponseEntity(String path) {
            if (!isRejected()) {
                return ResponseEntity.status(statusCode).body(body);
            }
            Map<String, Object> payload = errorBody != null
                    ? new LinkedHashMap<>(errorBody)
                    : new LinkedHashMap<>();
            if (path != null && !path.isBlank()) {
                payload.putIfAbsent("path", path);
            }
            return ResponseEntity.status(statusCode).body(Collections.unmodifiableMap(payload));
        }
    }

    /**
     * Validates mandatory {@code Idempotency-Key} requirements (non-null, non-blank, length 16..128).
     */
    public static String validateMandatoryKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new MissingIdempotencyKeyException("Header 'Idempotency-Key' is required for this operation.");
        }
        String trimmed = idempotencyKey.trim();
        if (trimmed.length() < MIN_KEY_LENGTH || trimmed.length() > MAX_KEY_LENGTH) {
            throw new MissingIdempotencyKeyException(
                    "Header 'Idempotency-Key' length must be between " + MIN_KEY_LENGTH + " and " + MAX_KEY_LENGTH + " characters."
            );
        }
        return trimmed;
    }

    /**
     * Executes a single-transaction command idempotently using {@link OperationOutcome} with default
     * 7-day full replay / 365-day tombstone retention.
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public <T> IdempotentOutcome<T> executeOutcome(
            UUID organizationId,
            UUID principalId,
            String operationScope,
            Map<String, ?> pathParams,
            String idempotencyKey,
            Object requestPayload,
            Class<T> responseType,
            Supplier<OperationOutcome<T>> action
    ) {
        return executeOutcome(
                organizationId,
                principalId,
                operationScope,
                pathParams,
                idempotencyKey,
                requestPayload,
                responseType,
                DEFAULT_REPLAY_TTL,
                DEFAULT_TOMBSTONE_TTL,
                action
        );
    }

    /**
     * Executes a single-transaction command idempotently using {@link OperationOutcome} with explicit retention windows.
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public <T> IdempotentOutcome<T> executeOutcome(
            UUID organizationId,
            UUID principalId,
            String operationScope,
            Map<String, ?> pathParams,
            String idempotencyKey,
            Object requestPayload,
            Class<T> responseType,
            Duration replayTtl,
            Duration tombstoneTtl,
            Supplier<OperationOutcome<T>> action
    ) {
        Objects.requireNonNull(organizationId, "organizationId must not be null");
        Objects.requireNonNull(principalId, "principalId must not be null");
        Objects.requireNonNull(operationScope, "operationScope must not be null");
        Objects.requireNonNull(replayTtl, "replayTtl must not be null");
        Objects.requireNonNull(tombstoneTtl, "tombstoneTtl must not be null");
        Objects.requireNonNull(action, "action must not be null");

        String trimmedKey = validateMandatoryKey(idempotencyKey);
        String requestHash = canonicalHasher.computeEnvelopeSha256(
                organizationId, principalId, operationScope, pathParams, requestPayload
        );

        Instant now = Instant.now();
        Instant expiresAt = now.plus(replayTtl);
        Instant tombstoneExpiresAt = now.plus(tombstoneTtl);
        UUID newRecordId = UUID.randomUUID();

        String claimSql = """
                INSERT INTO idempotency_records (
                    id, organization_id, principal_type, principal_id, operation_scope,
                    idempotency_key, request_hash, state, resource_id, response_status, response_body,
                    created_at, expires_at, tombstone_expires_at
                ) VALUES (
                    ?, ?, ?, ?, ?,
                    ?, ?, 'IN_PROGRESS', NULL, NULL, NULL,
                    ?, ?, ?
                ) ON CONFLICT (organization_id, principal_type, principal_id, operation_scope, idempotency_key)
                DO NOTHING
                RETURNING id;
                """;

        UUID insertedId = null;
        try {
            insertedId = jdbcTemplate.queryForObject(
                    claimSql,
                    UUID.class,
                    newRecordId,
                    organizationId,
                    PRINCIPAL_TYPE_USER,
                    principalId,
                    operationScope,
                    trimmedKey,
                    requestHash,
                    Timestamp.from(now),
                    Timestamp.from(expiresAt),
                    Timestamp.from(tombstoneExpiresAt)
            );
        } catch (EmptyResultDataAccessException ignored) {
            // Concurrent/duplicate record exists; proceed to FOR UPDATE lookup below.
        }

        if (insertedId != null) {
            OperationOutcome<T> outcome = Objects.requireNonNull(action.get(), "OperationOutcome must not be null");
            return completeClaimedOutcome(insertedId, organizationId, outcome);
        }

        String lockSql = """
                SELECT id, request_hash, state, resource_id, response_status, response_body, expires_at
                FROM idempotency_records
                WHERE organization_id = ?
                  AND principal_type = ?
                  AND principal_id = ?
                  AND operation_scope = ?
                  AND idempotency_key = ?
                FOR UPDATE;
                """;

        return jdbcTemplate.query(
                lockSql,
                rs -> {
                    if (!rs.next()) {
                        // Preceding holder rolled back between ON CONFLICT and SELECT FOR UPDATE; re-claim cleanly.
                        UUID fallbackId = UUID.randomUUID();
                        Instant fallbackNow = Instant.now();
                        OperationOutcome<T> outcome = Objects.requireNonNull(action.get(), "OperationOutcome must not be null");
                        SerializedOutcome serialized = serializeOutcome(outcome);
                        jdbcTemplate.update("""
                                INSERT INTO idempotency_records (
                                    id, organization_id, principal_type, principal_id, operation_scope,
                                    idempotency_key, request_hash, state, resource_id, response_status, response_body,
                                    created_at, expires_at, tombstone_expires_at
                                ) VALUES (
                                    ?, ?, ?, ?, ?,
                                    ?, ?, 'COMPLETED', ?, ?, ?::jsonb,
                                    ?, ?, ?
                                )
                                """,
                                fallbackId, organizationId, PRINCIPAL_TYPE_USER, principalId, operationScope,
                                trimmedKey, requestHash, serialized.resourceId(), serialized.status(), serialized.jsonBody(),
                                Timestamp.from(fallbackNow),
                                Timestamp.from(fallbackNow.plus(replayTtl)),
                                Timestamp.from(fallbackNow.plus(tombstoneTtl)));
                        return toOutcomeResult(outcome, serialized, false);
                    }

                    String existingHash = rs.getString("request_hash");
                    if (!requestHash.equals(existingHash)) {
                        throw new IdempotencyConflictException(
                                "Idempotency key '" + trimmedKey + "' has already been used with a different request payload."
                        );
                    }

                    String state = rs.getString("state");
                    UUID existingResourceId = rs.getObject("resource_id", UUID.class);
                    int status = rs.getInt("response_status");
                    boolean statusNull = rs.wasNull();

                    if ("IN_PROGRESS".equals(state) || statusNull) {
                        throw new IdempotencyConflictException(
                                "A request with idempotency key '" + trimmedKey + "' is currently being processed."
                        );
                    }

                    Timestamp expiresTs = rs.getTimestamp("expires_at");
                    boolean replayExpired = "EXPIRED_TOMBSTONE".equals(state)
                            || (expiresTs != null && !expiresTs.toInstant().isAfter(Instant.now()));
                    if (replayExpired) {
                        throw new IdempotencyExpiredException(operationScope, existingResourceId);
                    }

                    String responseBodyJson = rs.getString("response_body");
                    log.info("Replaying idempotently recorded outcome for key '{}', scope '{}', status {}",
                            trimmedKey, operationScope, status);

                    if (status >= 400) {
                        Map<String, Object> errorMap = fromJson(responseBodyJson, MAP_TYPE);
                        return new IdempotentOutcome<>(status, null, errorMap, existingResourceId, true);
                    }
                    T replayedBody = fromJson(responseBodyJson, responseType);
                    return new IdempotentOutcome<>(status, replayedBody, null, existingResourceId, true);
                },
                organizationId,
                PRINCIPAL_TYPE_USER,
                principalId,
                operationScope,
                trimmedKey
        );
    }

    /**
     * Legacy optional-key execution retained temporarily until M3/M4 services complete cutover to {@link #executeOutcome}.
     */
    @Transactional
    public <T> IdempotentResponse<T> executeWithStatus(
            UUID organizationId,
            UUID principalId,
            String operationScope,
            String idempotencyKey,
            Object requestPayload,
            Class<T> responseType,
            int intendedStatus,
            Supplier<T> action
    ) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return new IdempotentResponse<>(intendedStatus, action.get());
        }

        String trimmedKey = idempotencyKey.trim();
        String requestHash = canonicalHasher.computeEnvelopeSha256(
                organizationId, principalId, operationScope, Collections.emptyMap(), requestPayload
        );
        UUID newRecordId = UUID.randomUUID();

        String insertSql = """
                INSERT INTO idempotency_records (
                    id, organization_id, principal_type, principal_id, operation_scope,
                    idempotency_key, request_hash, state, response_status, response_body, created_at, expires_at, tombstone_expires_at
                ) VALUES (
                    ?, ?, ?, ?, ?,
                    ?, ?, 'IN_PROGRESS', NULL, NULL, NOW(), NOW() + INTERVAL '7 days', NOW() + INTERVAL '365 days'
                ) ON CONFLICT (organization_id, principal_type, principal_id, operation_scope, idempotency_key)
                DO NOTHING
                RETURNING id;
                """;

        UUID insertedId = null;
        try {
            insertedId = jdbcTemplate.queryForObject(
                    insertSql,
                    UUID.class,
                    newRecordId,
                    organizationId,
                    PRINCIPAL_TYPE_USER,
                    principalId,
                    operationScope,
                    trimmedKey,
                    requestHash
            );
        } catch (EmptyResultDataAccessException ex) {
            // Handled below
        }

        if (insertedId != null) {
            T response = action.get();
            persistResponse(insertedId, organizationId, intendedStatus, response);
            return new IdempotentResponse<>(intendedStatus, response);
        }

        String lockSql = """
                SELECT id, request_hash, state, resource_id, response_status, response_body, expires_at
                FROM idempotency_records
                WHERE organization_id = ?
                  AND principal_type = ?
                  AND principal_id = ?
                  AND operation_scope = ?
                  AND idempotency_key = ?
                FOR UPDATE;
                """;

        return jdbcTemplate.query(
                lockSql,
                rs -> {
                    if (!rs.next()) {
                        T fresh = action.get();
                        UUID fallbackId = UUID.randomUUID();
                        jdbcTemplate.update("""
                                INSERT INTO idempotency_records (
                                    id, organization_id, principal_type, principal_id, operation_scope,
                                    idempotency_key, request_hash, state, response_status, response_body,
                                    created_at, expires_at, tombstone_expires_at
                                ) VALUES (?, ?, ?, ?, ?, ?, ?, 'COMPLETED', ?, ?::jsonb, NOW(), NOW() + INTERVAL '7 days', NOW() + INTERVAL '365 days')
                                """,
                                fallbackId, organizationId, PRINCIPAL_TYPE_USER, principalId,
                                operationScope, trimmedKey, requestHash, intendedStatus, toJson(fresh));
                        return new IdempotentResponse<>(intendedStatus, fresh);
                    }

                    String existingHash = rs.getString("request_hash");
                    if (!requestHash.equals(existingHash)) {
                        throw new IdempotencyConflictException(
                                "Idempotency key '" + trimmedKey + "' has already been used with a different request payload."
                        );
                    }

                    String state = rs.getString("state");
                    UUID existingResourceId = rs.getObject("resource_id", UUID.class);
                    int status = rs.getInt("response_status");
                    if (rs.wasNull()) {
                        throw new IdempotencyConflictException(
                                "A request with idempotency key '" + trimmedKey + "' is currently being processed."
                        );
                    }

                    Timestamp expiresTs = rs.getTimestamp("expires_at");
                    if ("EXPIRED_TOMBSTONE".equals(state)
                            || (expiresTs != null && !expiresTs.toInstant().isAfter(Instant.now()))) {
                        throw new IdempotencyExpiredException(operationScope, existingResourceId);
                    }

                    String responseBodyJson = rs.getString("response_body");
                    log.info("Replaying idempotently recorded response for key '{}', scope '{}', status {}",
                            trimmedKey, operationScope, status);
                    return new IdempotentResponse<>(status, fromJson(responseBodyJson, responseType));
                },
                organizationId,
                PRINCIPAL_TYPE_USER,
                principalId,
                operationScope,
                trimmedKey
        );
    }

    @Transactional
    public <T> T execute(
            UUID organizationId,
            UUID principalId,
            String operationScope,
            String idempotencyKey,
            Object requestPayload,
            Class<T> responseType,
            int intendedStatus,
            Supplier<T> action
    ) {
        return executeWithStatus(organizationId, principalId, operationScope, idempotencyKey, requestPayload, responseType, intendedStatus, action).body();
    }

    @Transactional
    public <T> T execute(
            UUID organizationId,
            UUID principalId,
            String operationScope,
            String idempotencyKey,
            Object requestPayload,
            Class<T> responseType,
            Supplier<T> action
    ) {
        return execute(organizationId, principalId, operationScope, idempotencyKey, requestPayload, responseType, 200, action);
    }

    public String computeSha256(Object payload) {
        if (payload == null) {
            return "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
        }
        return canonicalHasher.computeNodeSha256(payload);
    }

    private <T> IdempotentOutcome<T> completeClaimedOutcome(
            UUID recordId,
            UUID organizationId,
            OperationOutcome<T> outcome
    ) {
        SerializedOutcome serialized = serializeOutcome(outcome);
        jdbcTemplate.update("""
                UPDATE idempotency_records
                SET state = 'COMPLETED',
                    resource_id = ?,
                    response_status = ?,
                    response_body = ?::jsonb
                WHERE id = ? AND organization_id = ?;
                """,
                serialized.resourceId(),
                serialized.status(),
                serialized.jsonBody(),
                recordId,
                organizationId
        );
        return toOutcomeResult(outcome, serialized, false);
    }

    private record SerializedOutcome(int status, UUID resourceId, String jsonBody, Map<String, Object> errorMap) {}

    private <T> SerializedOutcome serializeOutcome(OperationOutcome<T> outcome) {
        if (outcome instanceof OperationOutcome.Success<T> success) {
            return new SerializedOutcome(
                    success.httpStatus(),
                    success.resourceId(),
                    toJson(success.body()),
                    null
            );
        }
        OperationOutcome.Rejected<T> rejected = (OperationOutcome.Rejected<T>) outcome;
        Map<String, Object> errorMap = rejected.toErrorBody();
        return new SerializedOutcome(
                rejected.httpStatus(),
                rejected.resourceId(),
                toJson(errorMap),
                errorMap
        );
    }

    private <T> IdempotentOutcome<T> toOutcomeResult(
            OperationOutcome<T> outcome,
            SerializedOutcome serialized,
            boolean replayed
    ) {
        if (outcome instanceof OperationOutcome.Success<T> success) {
            return new IdempotentOutcome<>(
                    success.httpStatus(),
                    success.body(),
                    null,
                    success.resourceId(),
                    replayed
            );
        }
        return new IdempotentOutcome<>(
                serialized.status(),
                null,
                serialized.errorMap(),
                serialized.resourceId(),
                replayed
        );
    }

    private void persistResponse(UUID recordId, UUID organizationId, int status, Object response) {
        String json = toJson(response);
        String updateSql = """
                UPDATE idempotency_records
                SET state = 'COMPLETED', response_status = ?, response_body = ?::jsonb
                WHERE id = ? AND organization_id = ?;
                """;
        jdbcTemplate.update(updateSql, status, json, recordId, organizationId);
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize idempotent response payload", e);
        }
    }

    private <T> T fromJson(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to deserialize idempotent response payload", e);
        }
    }

    private <T> T fromJson(String json, TypeReference<T> typeRef) {
        try {
            return objectMapper.readValue(json, typeRef);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to deserialize idempotent response payload", e);
        }
    }
}
