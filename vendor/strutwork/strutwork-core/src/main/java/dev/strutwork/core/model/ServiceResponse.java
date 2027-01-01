package dev.strutwork.core.model;

import java.util.LinkedHashMap;
import java.util.Map;

/** Uniform envelope returned by every service on every transport. */
public record ServiceResponse<T>(ResponseHead head, T body, Map<String, Object> meta) {

    public ServiceResponse {
        meta = meta == null ? Map.of() : Map.copyOf(meta);
    }

    public static <T> ServiceResponse<T> success(String serviceId, String traceId, T body) {
        return new ServiceResponse<>(new ResponseHead(serviceId, traceId, 0, "OK", "Success"), body, Map.of());
    }

    public static <T> ServiceResponse<T> failure(String serviceId, String traceId, Outcome status, String code, String message) {
        return new ServiceResponse<>(new ResponseHead(serviceId, traceId, status.code(), code, message), null, Map.of());
    }

    /** Derived from the head; deliberately not a bean getter so it is not serialized. */
    public Outcome status() {
        return Outcome.fromCode(head.status());
    }

    public ServiceResponse<T> withMeta(String key, Object value) {
        Map<String, Object> merged = new LinkedHashMap<>(meta);
        merged.put(key, value);
        return new ServiceResponse<>(head, body, merged);
    }
}
