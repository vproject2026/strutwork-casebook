package dev.strutwork.core.model;

import java.time.Duration;

/**
 * What a transport hands to the endpoint before anything has been parsed or trusted.
 *
 * @param credential    secret presented by the caller, or null
 * @param principal     identity already established by the transport (event bindings), or null
 * @param budget        time budget requested by the caller, or null for the default
 * @param onBehalfOf    end user the caller says it acts for, or null
 * @param idempotencyKey caller's name for this request, so that repeating it has no further effect, or null
 */
public record RawRequest(String serviceId, String channel, byte[] body, String traceId, String credential,
                         Principal principal, boolean refresh, Duration budget, String onBehalfOf, String idempotencyKey) {

    public RawRequest(String serviceId, String channel, byte[] body, String traceId, String credential, Principal principal,
                      boolean refresh, Duration budget) {
        this(serviceId, channel, body, traceId, credential, principal, refresh, budget, null, null);
    }

    /** Excludes the credential and body so the request can never leak through a log statement. */
    @Override
    public String toString() {
        return "RawRequest[serviceId=" + serviceId + ", channel=" + channel + ", bytes=" + (body == null ? 0 : body.length) + "]";
    }
}
