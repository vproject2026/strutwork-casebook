package dev.strutwork.core.engine;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.service.StrutService;

/** Runs the developer's {@code checkRules} hook. */
public final class ValidationInterceptor implements ServiceInterceptor {

    @Override
    public int order() {
        return VALIDATION;
    }

    @Override
    public <I, O> ServiceResponse<O> intercept(StrutService<I, O> service, I request, ExecutionContext context, Chain<O> next) {
        service.checkRules(request, context);
        return next.proceed();
    }
}
