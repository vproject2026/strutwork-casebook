package dev.strutwork.core.model;

/** {@code code} is a stable, machine-readable reason; {@code message} is safe to show to a caller. */
public record ResponseHead(String serviceId, String traceId, int status, String code, String message) {
}
