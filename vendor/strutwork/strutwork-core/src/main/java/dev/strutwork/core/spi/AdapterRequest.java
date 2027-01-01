package dev.strutwork.core.spi;

import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** Request to an external system. {@code path} is relative to the adapter's configured base address. */
public record AdapterRequest(String method, String path, Map<String, String> query, Map<String, String> headers, JsonNode body) {

    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    public AdapterRequest {
        query = query == null ? Map.of() : Map.copyOf(query);
        headers = headers == null ? Map.of() : Map.copyOf(headers);
    }

    public static AdapterRequest get(String path) {
        return new AdapterRequest("GET", path, null, null, null);
    }

    /** @param idempotencyKey lets the call be retried safely; null means one attempt only */
    public static AdapterRequest post(String path, JsonNode body, String idempotencyKey) {
        return new AdapterRequest("POST", path, null, idempotencyKey == null ? null : Map.of(IDEMPOTENCY_KEY, idempotencyKey), body);
    }

    public boolean isIdempotent() {
        return Set.of("GET", "HEAD", "PUT", "DELETE").contains(method) || headers.containsKey(IDEMPOTENCY_KEY);
    }
}
