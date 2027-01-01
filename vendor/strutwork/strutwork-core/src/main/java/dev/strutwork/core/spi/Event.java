package dev.strutwork.core.spi;

import tools.jackson.databind.JsonNode;

/** {@code key} decides ordering: events with the same key are delivered in order. */
public record Event(String topic, String key, String traceId, JsonNode payload) {
}
