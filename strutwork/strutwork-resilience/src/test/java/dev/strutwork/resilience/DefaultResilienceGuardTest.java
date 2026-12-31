package dev.strutwork.resilience;

import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.error.StrutworkException;
import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.model.Principal;
import dev.strutwork.core.spi.ResilienceGuard.CallMode;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class DefaultResilienceGuardTest {

    private final DefaultResilienceGuard guard = new DefaultResilienceGuard(new ResilienceSettings(
            new ResilienceSettings.Policy(Duration.ofMillis(200), 1, Duration.ofMillis(20), 50, 8, Duration.ofMillis(300), 3, Duration.ofMillis(5)), Map.of()));
    private final ExecutionContext context = context(Duration.ofSeconds(10));
    private final AtomicInteger calls = new AtomicInteger();

    @AfterEach
    void close() {
        guard.close();
    }

    @Test
    void retriesIdempotentCallsOnly() {
        String result = guard.call("a", CallMode.IDEMPOTENT, context, () -> {
            if (calls.incrementAndGet() < 3) {
                throw new IllegalStateException("flaky");
            }
            return "ok";
        });
        assertThat(result).isEqualTo("ok");
        assertThat(calls).hasValue(3);

        calls.set(0);
        assertThat(statusOf("b", CallMode.SINGLE_ATTEMPT, this::fail)).isEqualTo(Outcome.SYSTEM_ERROR);
        assertThat(calls).hasValue(1);
    }

    @Test
    void businessFailuresAreNotRetriedAndDoNotOpenTheCircuit() {
        for (int i = 0; i < 10; i++) {
            assertThat(statusOf("a", CallMode.IDEMPOTENT, () -> {
                calls.incrementAndGet();
                throw new BusinessException("NO", "no");
            })).isEqualTo(Outcome.BUSINESS_RULE);
        }
        assertThat(calls).hasValue(10);
        assertThat(guard.circuitStates()).containsEntry("a", "CLOSED");
    }

    @Test
    void aBusyDependencyDoesNotOpenTheCircuit() {
        for (int i = 0; i < 10; i++) {
            statusOf("a", CallMode.IDEMPOTENT, () -> {
                calls.incrementAndGet();
                throw new SystemException(Outcome.OVERLOADED, "OVERLOADED", "busy", null);
            });
        }
        assertThat(calls).hasValue(10);
        assertThat(guard.circuitStates()).containsEntry("a", "CLOSED");
    }

    @Test
    void circuitOpensThenRecovers() throws Exception {
        for (int i = 0; i < 4; i++) {
            statusOf("a", CallMode.SINGLE_ATTEMPT, this::fail);
        }
        int before = calls.get();
        assertThat(statusOf("a", CallMode.SINGLE_ATTEMPT, this::fail)).isEqualTo(Outcome.CIRCUIT_OPEN);
        assertThat(calls).hasValue(before);
        Thread.sleep(350);
        assertThat(guard.<String>call("a", CallMode.SINGLE_ATTEMPT, context, () -> "ok")).isEqualTo("ok");
    }

    @Test
    void slowCallTimesOutAndIsInterrupted() throws Exception {
        CountDownLatch interrupted = new CountDownLatch(1);
        assertThat(statusOf("a", CallMode.SINGLE_ATTEMPT, () -> {
            try {
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
            return null;
        })).isEqualTo(Outcome.TIMEOUT);
        assertThat(interrupted.await(1, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void bulkheadRejectsAfterAShortWait() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread first = Thread.startVirtualThread(() -> guard.call("a", CallMode.CALLER_THREAD, context, () -> {
            started.countDown();
            release.await();
            return null;
        }));
        started.await();
        assertThat(statusOf("a", CallMode.IDEMPOTENT, () -> "x")).isEqualTo(Outcome.OVERLOADED);
        release.countDown();
        first.join();
    }

    @Test
    void spentDeadlineStopsTheCallBeforeItStarts() {
        SystemException e = catchThrowableOfType(SystemException.class,
                () -> guard.call("a", CallMode.IDEMPOTENT, context(Duration.ZERO), this::fail));
        assertThat(e.code()).isEqualTo("DEADLINE_EXCEEDED");
        assertThat(calls).hasValue(0);
    }

    private String fail() {
        calls.incrementAndGet();
        throw new IllegalStateException("down");
    }

    private <T> Outcome statusOf(String name, CallMode mode, Callable<T> action) {
        return catchThrowableOfType(StrutworkException.class, () -> guard.call(name, mode, context, action)).status();
    }

    private static ExecutionContext context(Duration budget) {
        return ExecutionContext.of("trace-0001", Principal.ANONYMOUS, "test", budget);
    }
}
