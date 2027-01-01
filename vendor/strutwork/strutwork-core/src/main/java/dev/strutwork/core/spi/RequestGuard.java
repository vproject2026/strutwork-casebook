package dev.strutwork.core.spi;

import dev.strutwork.core.service.ServiceDescriptor;
import tools.jackson.databind.JsonNode;

/**
 * Inspects the raw JSON before it becomes a typed request.
 * Throw a {@link dev.strutwork.core.error.BusinessException} to reject it.
 */
@FunctionalInterface
public interface RequestGuard {

    void check(ServiceDescriptor<?, ?> descriptor, JsonNode body);
}
