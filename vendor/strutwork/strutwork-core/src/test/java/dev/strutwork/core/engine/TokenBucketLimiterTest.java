package dev.strutwork.core.engine;

import dev.strutwork.core.model.Principal;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TokenBucketLimiterTest {

    @Test
    void refillsOverTimeAndKeepsCallersApart() {
        long[] now = {0};
        TokenBucketLimiter limiter = new TokenBucketLimiter(Map.of("agent", 2), 0, () -> now[0]);
        Principal agent = new Principal("agent", Set.of());
        assertThat(limiter.tryAcquire(agent)).isTrue();
        assertThat(limiter.tryAcquire(agent)).isTrue();
        assertThat(limiter.tryAcquire(agent)).isFalse();
        for (int i = 0; i < 100; i++) {
            assertThat(limiter.tryAcquire(new Principal("other", Set.of()))).isTrue();
        }
        now[0] = 30_000_000_000L;
        assertThat(limiter.tryAcquire(agent)).isTrue();
        assertThat(limiter.tryAcquire(agent)).isFalse();
        now[0] = 3_600_000_000_000L;
        assertThat(limiter.tryAcquire(agent)).isTrue();
        assertThat(limiter.tryAcquire(agent)).isTrue();
        assertThat(limiter.tryAcquire(agent)).isFalse();
    }
}
