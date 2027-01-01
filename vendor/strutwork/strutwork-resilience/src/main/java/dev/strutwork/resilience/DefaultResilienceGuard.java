package dev.strutwork.resilience;

import dev.strutwork.core.error.StrutworkException;
import dev.strutwork.core.error.StrutworkExceptions;
import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.logging.TraceScope;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.spi.ResilienceGuard;
import dev.strutwork.core.spi.ResilienceGuard.CallMode;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/**
 * Applies, from the outside in: retry, circuit breaker, bulkhead, timeout.
 * Business failures pass straight through; they are neither retried nor counted.
 */
public final class DefaultResilienceGuard implements ResilienceGuard, AutoCloseable {

    private final ResilienceSettings settings;
    private final Map<String, Instance> instances = new ConcurrentHashMap<>();
    private final BiConsumer<String, BooleanSupplier> onCreate;
    private final ExecutorService executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("strutwork-call-", 0).factory());

    private record Instance(Duration timeout, CircuitBreaker breaker, Bulkhead bulkhead, Retry retry) {
    }

    public DefaultResilienceGuard(ResilienceSettings settings) {
        this(settings, (name, isOpen) -> { });
    }

    /** @param onCreate receives each circuit's name and a check for whether it is open, for example to register a gauge */
    public DefaultResilienceGuard(ResilienceSettings settings, BiConsumer<String, BooleanSupplier> onCreate) {
        this.settings = settings;
        this.onCreate = onCreate;
    }

    @Override
    public <T> T call(String name, CallMode mode, ExecutionContext context, Callable<T> action) {
        Instance instance = instances.computeIfAbsent(name, this::create);
        Callable<T> timed = mode == CallMode.CALLER_THREAD ? action : () -> withTimeout(name, instance.timeout(), context, action);
        Callable<T> guarded = () -> {
            requireTime(name, context);
            try {
                return CircuitBreaker.decorateCallable(instance.breaker(), Bulkhead.decorateCallable(instance.bulkhead(), timed)).call();
            } catch (Exception e) {
                throw translate(name, e);
            }
        };
        try {
            return mode == CallMode.IDEMPOTENT ? Retry.decorateCallable(instance.retry(), guarded).call() : guarded.call();
        } catch (Exception e) {
            throw translate(name, e);
        }
    }

    /** Breaker name to state, for metrics and health. */
    public Map<String, String> circuitStates() {
        Map<String, String> states = new TreeMap<>();
        instances.forEach((name, instance) -> states.put(name, instance.breaker().getState().name()));
        return states;
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }

    private Instance create(String name) {
        ResilienceSettings.Policy policy = settings.forName(name);
        CircuitBreaker breaker = CircuitBreaker.of(name, CircuitBreakerConfig.custom()
                .failureRateThreshold(policy.failureRate())
                .slidingWindowSize(policy.window())
                .minimumNumberOfCalls(Math.max(1, policy.window() / 2))
                .waitDurationInOpenState(policy.openFor())
                .permittedNumberOfCallsInHalfOpenState(3)
                .recordException(e -> !isOverload(e) && StrutworkExceptions.from(e).status().isSystemFailure())
                .ignoreException(DefaultResilienceGuard::isOverload)
                .build());
        Bulkhead bulkhead = Bulkhead.of(name, BulkheadConfig.custom()
                .maxConcurrentCalls(policy.maxConcurrent()).maxWaitDuration(policy.maxWait()).build());
        Retry retry = Retry.of(name, RetryConfig.custom()
                .maxAttempts(policy.maxAttempts())
                .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(policy.retryDelay(), 2.0, 0.5))
                .retryOnException(DefaultResilienceGuard::isRetryable)
                .build());
        onCreate.accept(name, () -> breaker.getState() == CircuitBreaker.State.OPEN);
        return new Instance(policy.timeout(), breaker, bulkhead, retry);
    }

    /**
     * A refusal is not a breakdown. If it opened the circuit, a dependency that turns away a tenth of the calls
     * would lose the other nine tenths as well.
     */
    private static boolean isOverload(Throwable e) {
        return e instanceof BulkheadFullException || e instanceof StrutworkException m && m.status() == Outcome.OVERLOADED;
    }

    private static boolean isRetryable(Throwable e) {
        // Retrying a rejected call would add load exactly when there is too much of it.
        return e instanceof SystemException s && s.status() != Outcome.CIRCUIT_OPEN && s.status() != Outcome.OVERLOADED
                && !"DEADLINE_EXCEEDED".equals(s.code());
    }

    private <T> T withTimeout(String name, Duration limit, ExecutionContext context, Callable<T> action) throws Exception {
        Duration remaining = context.remaining();
        Duration wait = remaining.compareTo(limit) < 0 ? remaining : limit;
        Future<T> future = executor.submit(() -> {
            try (TraceScope ignored = TraceScope.open(context.traceId())) {
                return action.call();
            }
        });
        try {
            return future.get(wait.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new SystemException(Outcome.TIMEOUT, "TIMEOUT", name + " did not answer in time", e);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception cause ? cause : e;
        } catch (InterruptedException e) {
            future.cancel(true);
            throw e;
        }
    }

    private static void requireTime(String name, ExecutionContext context) {
        if (context.remaining().isZero()) {
            throw new SystemException(Outcome.TIMEOUT, "DEADLINE_EXCEEDED", "The request ran out of time before calling " + name, null);
        }
    }

    private static StrutworkException translate(String name, Exception e) {
        if (e instanceof CallNotPermittedException) {
            return new SystemException(Outcome.CIRCUIT_OPEN, "CIRCUIT_OPEN", name + " is temporarily unavailable", e);
        }
        if (e instanceof BulkheadFullException) {
            return new SystemException(Outcome.OVERLOADED, "OVERLOADED", name + " is handling too many requests", e);
        }
        if (e instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        }
        return StrutworkExceptions.from(e);
    }
}
