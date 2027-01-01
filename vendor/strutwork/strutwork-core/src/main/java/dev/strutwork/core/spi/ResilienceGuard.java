package dev.strutwork.core.spi;

import dev.strutwork.core.model.ExecutionContext;
import java.util.concurrent.Callable;

/** Runs a call to a dependency under the protection configured for {@code name}. */
@FunctionalInterface
public interface ResilienceGuard {

    <T> T call(String name, CallMode mode, ExecutionContext context, Callable<T> action);

    enum CallMode {
        /** Safe to repeat: timed out, and retried on system failure. */
        IDEMPOTENT,
        /** Timed out, but attempted once only. */
        SINGLE_ATTEMPT,
        /** Runs on the calling thread; the action enforces its own timeout. Used for database transactions. */
        CALLER_THREAD
    }

    /** No protection. Intended for unit tests. */
    static ResilienceGuard none() {
        return new ResilienceGuard() {
            @Override
            public <T> T call(String name, CallMode mode, ExecutionContext context, Callable<T> action) {
                try {
                    return action.call();
                } catch (Exception e) {
                    throw dev.strutwork.core.error.StrutworkExceptions.from(e);
                }
            }
        };
    }
}
