package dev.strutwork.core.service;

import java.time.Duration;
import java.util.Objects;

/**
 * How a service's successful responses are cached.
 *
 * @param ttl          how long a response is served without calling the service
 * @param staleTtl     how long it stays available as a fallback for system failures; zero disables the fallback
 * @param perCaller    true to keep a separate entry per caller, the safe default
 * @param allowRefresh true to let callers bypass the lookup
 */
public record CachePolicy(Duration ttl, Duration staleTtl, boolean perCaller, boolean allowRefresh) {

    public CachePolicy {
        Objects.requireNonNull(ttl);
        Objects.requireNonNull(staleTtl);
        if (ttl.isNegative() || ttl.isZero() || staleTtl.isNegative()) {
            throw new IllegalArgumentException("ttl must be positive and staleTtl must not be negative");
        }
    }

    public static CachePolicy of(Duration ttl) {
        return new CachePolicy(ttl, Duration.ZERO, true, true);
    }

    public CachePolicy staleFor(Duration duration) {
        return new CachePolicy(ttl, duration, perCaller, allowRefresh);
    }

    /** Only for responses that are identical for everyone allowed to call the service. */
    public CachePolicy sharedAcrossCallers() {
        return new CachePolicy(ttl, staleTtl, false, allowRefresh);
    }

    public CachePolicy withoutRefresh() {
        return new CachePolicy(ttl, staleTtl, perCaller, false);
    }
}
