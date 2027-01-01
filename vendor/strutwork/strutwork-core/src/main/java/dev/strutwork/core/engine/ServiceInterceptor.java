package dev.strutwork.core.engine;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.service.StrutService;

/**
 * One cross-cutting concern applied around every service call. Lower order runs further out.
 * Register a bean of this type to add behaviour without touching the framework.
 */
public interface ServiceInterceptor {

    int OBSERVABILITY = 100;
    int AUTHORIZATION = 200;
    int VALIDATION = 300;
    int CACHE = 400;

    int order();

    <I, O> ServiceResponse<O> intercept(StrutService<I, O> service, I request, ExecutionContext context, Chain<O> next);

    /** Continues with the remaining interceptors and the service. Never throws; failures become responses. */
    @FunctionalInterface
    interface Chain<O> {
        ServiceResponse<O> proceed();
    }
}
