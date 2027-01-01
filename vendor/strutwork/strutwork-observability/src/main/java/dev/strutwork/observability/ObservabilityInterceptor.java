package dev.strutwork.observability;

import dev.strutwork.core.engine.ServiceInterceptor;
import dev.strutwork.core.logging.StructuredLogger;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.service.StrutService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/** Logs one line and records one timer per service call. Payloads are logged at DEBUG only, and masked. */
public final class ObservabilityInterceptor implements ServiceInterceptor {

    private final MeterRegistry meters;
    private final StructuredLogger log;

    public ObservabilityInterceptor(MeterRegistry meters, StructuredLogger log) {
        this.meters = meters;
        this.log = log;
    }

    @Override
    public int order() {
        return OBSERVABILITY;
    }

    @Override
    public <I, O> ServiceResponse<O> intercept(StrutService<I, O> service, I request, ExecutionContext context, Chain<O> next) {
        String id = service.descriptor().id();
        long start = System.nanoTime();
        if (log.isDebugEnabled()) {
            log.debug("service.request", "service", id, "body", request);
        }
        ServiceResponse<O> response = next.proceed();
        long elapsed = System.nanoTime() - start;
        String cache = String.valueOf(response.meta().getOrDefault("cache", "none"));
        meters.timer("strutwork.service", "service", id, "status", response.status().name(), "cache", cache)
                .record(Duration.ofNanos(elapsed));
        Object[] fields = {"service", id, "status", response.head().status(), "code", response.head().code(),
                "durationMs", TimeUnit.NANOSECONDS.toMillis(elapsed), "channel", context.channel(),
                "caller", context.principal().id(), "onBehalfOf", context.onBehalfOf(), "cache", cache};
        if (response.status().isSystemFailure()) {
            log.warn("service.completed", fields);
        } else {
            log.info("service.completed", fields);
        }
        if (log.isDebugEnabled()) {
            log.debug("service.response", "service", id, "body", response.body());
        }
        return response;
    }
}
