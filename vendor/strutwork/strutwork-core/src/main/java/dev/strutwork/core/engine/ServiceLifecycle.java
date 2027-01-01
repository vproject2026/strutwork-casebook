package dev.strutwork.core.engine;

import dev.strutwork.core.error.StrutworkExceptions;
import dev.strutwork.core.logging.StructuredLogger;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.service.StrutService;
import java.util.Comparator;
import java.util.List;

/** Runs a service inside the ordered interceptors and turns every outcome into a response. */
public final class ServiceLifecycle {

    private final List<ServiceInterceptor> interceptors;
    private final StructuredLogger log;

    public ServiceLifecycle(List<ServiceInterceptor> interceptors, StructuredLogger log) {
        this.interceptors = interceptors.stream().sorted(Comparator.comparingInt(ServiceInterceptor::order)).toList();
        this.log = log;
    }

    public <I, O> ServiceResponse<O> execute(StrutService<I, O> service, I request, ExecutionContext context) {
        return step(0, service, request, context);
    }

    private <I, O> ServiceResponse<O> step(int index, StrutService<I, O> service, I request, ExecutionContext context) {
        String serviceId = service.descriptor().id();
        try {
            if (index < interceptors.size()) {
                return interceptors.get(index).intercept(service, request, context,
                        () -> step(index + 1, service, request, context));
            }
            if (context.remaining().isZero()) {
                return ServiceResponse.failure(serviceId, context.traceId(), Outcome.TIMEOUT, "DEADLINE_EXCEEDED",
                        "The request ran out of time");
            }
            return ServiceResponse.success(serviceId, context.traceId(), service.invoke(request, context));
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (StrutworkExceptions.from(e).status().isSystemFailure()) {
                log.error("service.failure", e, "service", serviceId);
            }
            return StrutworkExceptions.toResponse(serviceId, context.traceId(), e);
        }
    }
}
