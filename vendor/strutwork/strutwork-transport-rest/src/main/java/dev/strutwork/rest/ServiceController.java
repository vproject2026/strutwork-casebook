package dev.strutwork.rest;

import dev.strutwork.core.engine.ServiceEntryPoint;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.model.RawRequest;
import dev.strutwork.core.spi.TransportHeaders;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

/** Extend this to give a service its own URL; {@link #serve} does the rest. */
public abstract class ServiceController {

    private final ServiceEntryPoint endpoint;

    protected ServiceController(ServiceEntryPoint endpoint) {
        this.endpoint = endpoint;
    }

    protected final ResponseEntity<ServiceResponse<JsonNode>> serve(String serviceId, HttpServletRequest http) throws IOException {
        // One byte over the limit is enough for the endpoint to refuse the request without reading the rest.
        byte[] body = http.getInputStream().readNBytes(endpoint.maxBodyBytes() + 1);
        ServiceResponse<JsonNode> response = endpoint.handle(new RawRequest(serviceId, "rest", body,
                http.getHeader(TransportHeaders.TRACE_ID), http.getHeader(TransportHeaders.API_KEY), null,
                "1".equals(http.getHeader(TransportHeaders.REFRESH)), budget(http.getHeader(TransportHeaders.BUDGET_MS)),
                http.getHeader(TransportHeaders.ON_BEHALF_OF), http.getHeader(TransportHeaders.IDEMPOTENCY_KEY)));
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(httpStatus(response.status()))
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header(TransportHeaders.TRACE_ID, response.head().traceId());
        if (response.status() == Outcome.CIRCUIT_OPEN || response.status() == Outcome.OVERLOADED
                || response.status() == Outcome.RATE_LIMITED) {
            builder.header("Retry-After", "5");
        }
        return builder.body(response);
    }

    static int httpStatus(Outcome status) {
        return switch (status) {
            case SUCCESS -> 200;
            case INVALID_REQUEST -> 400;
            case UNAUTHENTICATED -> 401;
            case FORBIDDEN -> 403;
            case RATE_LIMITED -> 429;
            case NOT_FOUND -> 404;
            case BUSINESS_RULE -> 409;
            case SYSTEM_ERROR -> 500;
            case DOWNSTREAM_ERROR -> 502;
            case CIRCUIT_OPEN, OVERLOADED -> 503;
            case TIMEOUT -> 504;
        };
    }

    private static Duration budget(String header) {
        try {
            return header == null ? null : Duration.ofMillis(Long.parseLong(header));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
