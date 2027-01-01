package dev.strutwork.validation;

import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.service.ServiceDescriptor;
import dev.strutwork.core.spi.RequestGuard;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Rejects text that contains active HTML. An extra barrier for applications that never accept markup;
 * user interfaces must still encode what they display.
 */
public final class MarkupGuard implements RequestGuard {

    private static final Pattern ACTIVE = Pattern.compile(
            "<\\s*/?\\s*(script|iframe|object|embed|svg|img|link|style|meta|base|form)\\b|javascript\\s*:|<[^>]{0,500}\\bon[a-z]{3,20}\\s*=",
            Pattern.CASE_INSENSITIVE);

    @Override
    public void check(ServiceDescriptor<?, ?> descriptor, JsonNode body) {
        if (body.isString() && ACTIVE.matcher(body.stringValue()).find()) {
            throw BusinessException.invalid("Markup is not allowed in request values");
        }
        body.forEach(child -> check(descriptor, child));
    }
}
