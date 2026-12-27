package com.ronald.crm.workflow.service;

import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Encodes a {@code CUSTOM} {@link com.ronald.crm.workflow.domain.WorkflowAction}'s freeform handler
 * parameters as canonical JSON for storage in {@code WorkflowAction#actionParams}, and decodes them
 * back -- same "typed value as string, decoded by the consumer" convention the rest of the metadata
 * model uses (e.g. {@code InstancePropertyValue#getValue()}), just with a JSON object instead of a
 * single scalar since a handler's parameters are an arbitrary string-to-string map. Round-trips
 * {@code null} to {@code null} (no params set), not an empty map, so a response that never had
 * {@code actionParams} serializes as {@code null}, not {@code {}}.
 */
@Component
@RequiredArgsConstructor
public class WorkflowActionParamsCodec {

    private final ObjectMapper objectMapper;

    public String encode(Map<String, String> params) {
        if (params == null || params.isEmpty()) {
            return null;
        }
        return objectMapper.writeValueAsString(params);
    }

    @SuppressWarnings("unchecked")
    public Map<String, String> decode(String json) {
        if (json == null) {
            return null;
        }
        // Every value in the stored JSON is a plain string (encode() only ever writes Map<String,
        // String>), so a raw Map read always deserializes to Map<String, String> at runtime; the cast
        // just restores that static type without needing a TypeReference/JavaType for this one shape.
        return (Map<String, String>) (Map<?, ?>) objectMapper.readValue(json, Map.class);
    }
}
