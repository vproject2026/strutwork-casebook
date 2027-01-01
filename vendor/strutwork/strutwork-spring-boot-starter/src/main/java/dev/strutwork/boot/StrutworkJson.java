package dev.strutwork.boot;

import tools.jackson.databind.json.JsonMapper;

/** The framework's own mapper, kept apart from the application's so that customizing one cannot break the other. */
public record StrutworkJson(JsonMapper mapper) {
}
