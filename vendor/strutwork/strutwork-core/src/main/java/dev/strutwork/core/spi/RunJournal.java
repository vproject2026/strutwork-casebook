package dev.strutwork.core.spi;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * Durable record of orchestrations in progress, so that work interrupted by a crash can be undone later.
 * Holds identifiers only, never request data. It can also remember callers' idempotency keys, in the same transactions,
 * so that a key and the run it started can never disagree.
 */
public interface RunJournal {

    /** @param onBehalfOf end user the principal acted for, or null */
    record Run(String executionId, String serviceId, String traceId, String principal, Set<String> roles, String onBehalfOf) {
    }

    /**
     * @param hash        identifies caller, user, service and idempotency key
     * @param fingerprint identifies the request's content
     */
    record Key(String hash, String fingerprint) {
    }

    enum ClaimStatus { STARTED, IN_PROGRESS, FINISHED, DIFFERENT_REQUEST }

    /** @param response the first run's response when the status is {@code FINISHED}, otherwise null */
    record Claim(ClaimStatus status, byte[] response) {
    }

    /** Must be durable on return; the orchestration makes no change before that. */
    void started(Run run);

    /** Closes a run. Throws when recovery has already taken it over, because it is then being undone. */
    void finished(String executionId);

    /** Removes a run whose compensation is complete, and frees its idempotency key for another try. */
    void compensated(String executionId);

    /** Takes over runs last touched before the given time. Each run is handed to one caller only. */
    List<Run> claimAbandoned(Instant touchedBefore, int limit);

    /** True when the three methods below work. */
    default boolean remembersKeys() {
        return false;
    }

    /** Like {@link #started}, but only when the key is not in use; otherwise records nothing and tells what the key stands for. */
    default Claim startedWithKey(Run run, Key key) {
        throw new UnsupportedOperationException();
    }

    /** Like {@link #finished}, and keeps the response for repeats of the same request. */
    default void finishedWithKey(String executionId, byte[] response) {
        throw new UnsupportedOperationException();
    }

    /** Forgets finished keys whose retention time has passed. */
    default void forgetExpiredKeys(Instant now) {
    }
}
