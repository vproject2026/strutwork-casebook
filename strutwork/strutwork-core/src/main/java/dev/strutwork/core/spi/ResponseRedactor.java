package dev.strutwork.core.spi;

import tools.jackson.databind.JsonNode;

/** Masks a response before it leaves to a party that must not see sensitive fields, such as a language model. */
@FunctionalInterface
public interface ResponseRedactor {

    /** Throws when the value cannot be masked; nothing may be sent then. */
    JsonNode redact(Object value);
}
