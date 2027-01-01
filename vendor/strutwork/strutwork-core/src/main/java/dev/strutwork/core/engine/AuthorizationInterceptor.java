package dev.strutwork.core.engine;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.service.StrutService;
import dev.strutwork.core.service.ServiceDescriptor;

/** Applies to local calls as well as transport calls, so an orchestration cannot widen a caller's rights. */
public final class AuthorizationInterceptor implements ServiceInterceptor {

    @Override
    public int order() {
        return AUTHORIZATION;
    }

    @Override
    public <I, O> ServiceResponse<O> intercept(StrutService<I, O> service, I request, ExecutionContext context, Chain<O> next) {
        ServiceDescriptor<I, O> descriptor = service.descriptor();
        if (!descriptor.allows(context.principal())) {
            return context.principal().isAnonymous()
                    ? ServiceResponse.failure(descriptor.id(), context.traceId(), Outcome.UNAUTHENTICATED,
                            "UNAUTHENTICATED", "A valid credential is required")
                    : ServiceResponse.failure(descriptor.id(), context.traceId(), Outcome.FORBIDDEN,
                            "FORBIDDEN", "The caller may not use this service");
        }
        return next.proceed();
    }
}
