package com.stockguard.shared.idempotency;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.stockguard.shared.validation.NumericQuantityValidator;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Computes deterministic, typed canonical SHA-256 request digests for idempotency keys
 * per Blueprint §6.2 / ADR-007.
 * <p>
 * Rules enforced on the envelope {@code { orgId, principalId, scope, pathParams, body }}:
 * <ul>
 *   <li>Object keys are sorted lexicographically</li>
 *   <li>Object properties whose value is JSON {@code null} are omitted</li>
 *   <li>Array element ordering is preserved</li>
 *   <li>Numeric values are normalized cleanly ({@code -0.0 -> 0}, plain stripped decimal)</li>
 * </ul>
 */
public final class IdempotencyCanonicalHasher {

    private final ObjectMapper objectMapper;

    public IdempotencyCanonicalHasher(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public String computeEnvelopeSha256(
            UUID organizationId,
            UUID principalId,
            String operationScope,
            Map<String, ?> pathParams,
            Object payload
    ) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("orgId", organizationId != null ? organizationId.toString() : null);
        envelope.put("principalId", principalId != null ? principalId.toString() : null);
        envelope.put("scope", operationScope);
        envelope.put("pathParams", pathParams != null && !pathParams.isEmpty() ? pathParams : null);
        envelope.put("body", payload);
        return computeNodeSha256(envelope);
    }

    public String computeNodeSha256(Object value) {
        try {
            JsonNode tree = value == null
                    ? JsonNodeFactory.instance.nullNode()
                    : objectMapper.valueToTree(value);
            JsonNode normalized = normalizeNode(tree);
            String canonicalJson = objectMapper.writeValueAsString(normalized);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(canonicalJson.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashBytes);
        } catch (NoSuchAlgorithmException | RuntimeException ex) {
            throw new IllegalStateException("Failed to compute canonical SHA-256 request digest", ex);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize canonical request digest", ex);
        }
    }

    private JsonNode normalizeNode(JsonNode node) {
        if (node == null || node.isNull()) {
            return JsonNodeFactory.instance.nullNode();
        }
        if (node.isObject()) {
            TreeMap<String, JsonNode> sorted = new TreeMap<>();
            var fields = node.fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                JsonNode child = entry.getValue();
                if (child != null && !child.isNull()) {
                    sorted.put(entry.getKey(), normalizeNode(child));
                }
            }
            ObjectNode objectNode = JsonNodeFactory.instance.objectNode();
            sorted.forEach(objectNode::set);
            return objectNode;
        }
        if (node.isArray()) {
            ArrayNode arrayNode = JsonNodeFactory.instance.arrayNode();
            for (JsonNode item : node) {
                arrayNode.add(normalizeNode(item));
            }
            return arrayNode;
        }
        if (node.isNumber()) {
            return JsonNodeFactory.instance.numberNode(NumericQuantityValidator.normalize(node.decimalValue()));
        }
        return node;
    }
}
