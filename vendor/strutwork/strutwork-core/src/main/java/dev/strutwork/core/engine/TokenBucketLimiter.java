package dev.strutwork.core.engine;

import dev.strutwork.core.model.Principal;
import dev.strutwork.core.spi.CallerLimiter;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Allows each caller a number of requests per minute, on average. Unused allowance builds up to one minute's worth.
 * Counted in memory, so each instance of an application grants the full allowance.
 */
public final class TokenBucketLimiter implements CallerLimiter {

    private static final double NANOS_PER_MINUTE = 60e9;
    private static final int CLEAN_UP_ABOVE = 10_000;

    private record Bucket(double tokens, long updatedAt) {
    }

    private final Map<String, Integer> perMinute;
    private final int defaultPerMinute;
    private final LongSupplier nanoTime;
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    /**
     * @param perMinute        limits by principal id
     * @param defaultPerMinute limit for everyone else, or 0 for none
     */
    public TokenBucketLimiter(Map<String, Integer> perMinute, int defaultPerMinute) {
        this(perMinute, defaultPerMinute, System::nanoTime);
    }

    TokenBucketLimiter(Map<String, Integer> perMinute, int defaultPerMinute, LongSupplier nanoTime) {
        this.perMinute = Map.copyOf(perMinute);
        this.defaultPerMinute = defaultPerMinute;
        this.nanoTime = nanoTime;
    }

    @Override
    public boolean tryAcquire(Principal caller) {
        int limit = perMinute.getOrDefault(caller.id(), defaultPerMinute);
        if (limit <= 0) {
            return true;
        }
        long now = nanoTime.getAsLong();
        if (buckets.size() > CLEAN_UP_ABOVE) {
            // A bucket untouched for a minute is full again, which is the same as having none.
            buckets.values().removeIf(bucket -> now - bucket.updatedAt() > NANOS_PER_MINUTE);
        }
        boolean[] allowed = new boolean[1];
        buckets.compute(caller.id(), (id, bucket) -> {
            double tokens = bucket == null ? limit
                    : Math.min(limit, bucket.tokens() + Math.max(0, now - bucket.updatedAt()) * limit / NANOS_PER_MINUTE);
            allowed[0] = tokens >= 1;
            return new Bucket(allowed[0] ? tokens - 1 : tokens, now);
        });
        return allowed[0];
    }
}
