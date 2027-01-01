package dev.strutwork.core.model;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Per-request state, passed explicitly so it survives thread hops.
 *
 * @param refresh         true when the caller asked to bypass the response cache
 * @param deadline        instant after which the caller no longer wants an answer
 * @param embeddedService inner service id when an outer orchestration wraps it, otherwise null
 * @param depth           nesting level of local calls, used to stop cyclic orchestrations
 * @param onBehalfOf      end user the principal acts for, or null when it acts for itself
 * @param idempotencyKey  caller's name for this request, or null; applies to the outermost service only
 * @param readOnly        true once a read-only service is running; services that change data then refuse
 */
public record ExecutionContext(String traceId, Principal principal, String channel, boolean refresh,
                               Instant deadline, String embeddedService, int depth, String onBehalfOf,
                               String idempotencyKey, boolean readOnly) {

    public ExecutionContext {
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(principal, "principal");
        Objects.requireNonNull(deadline, "deadline");
    }

    public static ExecutionContext of(String traceId, Principal principal, String channel, Duration budget) {
        return new ExecutionContext(traceId, principal, channel, false, Instant.now().plus(budget), null, 0, null, null, false);
    }

    /** The person or system the work is for. Use this, not the principal, to decide whose data is meant. */
    public String userId() {
        return onBehalfOf != null ? onBehalfOf : principal.id();
    }

    public Duration remaining() {
        Duration left = Duration.between(Instant.now(), deadline);
        return left.isNegative() ? Duration.ZERO : left;
    }

    public ExecutionContext withRefresh(boolean value) {
        return new ExecutionContext(traceId, principal, channel, value, deadline, embeddedService, depth, onBehalfOf, idempotencyKey, readOnly);
    }

    public ExecutionContext withEmbeddedService(String serviceId) {
        return new ExecutionContext(traceId, principal, channel, refresh, deadline, serviceId, depth, onBehalfOf, idempotencyKey, readOnly);
    }

    public ExecutionContext withOnBehalfOf(String user) {
        return new ExecutionContext(traceId, principal, channel, refresh, deadline, embeddedService, depth, user, idempotencyKey, readOnly);
    }

    public ExecutionContext withIdempotencyKey(String key) {
        return new ExecutionContext(traceId, principal, channel, refresh, deadline, embeddedService, depth, onBehalfOf, key, readOnly);
    }

    /** There is no way back, so nothing below a read-only service can lift the restriction. */
    public ExecutionContext asReadOnly() {
        return new ExecutionContext(traceId, principal, channel, refresh, deadline, embeddedService, depth, onBehalfOf, idempotencyKey, true);
    }

    public ExecutionContext nested() {
        return new ExecutionContext(traceId, principal, channel, refresh, deadline, embeddedService, depth + 1, onBehalfOf, null, readOnly);
    }

    /** Fresh time budget, for work such as compensation that must run even after the request timed out. */
    public ExecutionContext withBudget(Duration budget) {
        return new ExecutionContext(traceId, principal, channel, refresh, Instant.now().plus(budget), embeddedService, depth, onBehalfOf,
                idempotencyKey, readOnly);
    }
}
