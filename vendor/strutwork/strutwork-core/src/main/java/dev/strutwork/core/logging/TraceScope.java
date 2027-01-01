package dev.strutwork.core.logging;

import org.slf4j.MDC;

/** Puts the trace id in the logging context and restores the previous value on close. */
public final class TraceScope implements AutoCloseable {

    public static final String KEY = "traceId";

    private final String previous;

    private TraceScope(String previous) {
        this.previous = previous;
    }

    public static TraceScope open(String traceId) {
        TraceScope scope = new TraceScope(MDC.get(KEY));
        MDC.put(KEY, traceId);
        return scope;
    }

    @Override
    public void close() {
        if (previous == null) {
            MDC.remove(KEY);
        } else {
            MDC.put(KEY, previous);
        }
    }
}
