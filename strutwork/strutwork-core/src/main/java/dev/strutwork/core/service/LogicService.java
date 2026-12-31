package dev.strutwork.core.service;

import dev.strutwork.core.model.ExecutionContext;

/** Family for plain business logic. */
public abstract class LogicService<I, O> extends StrutService<I, O> {

    protected LogicService(ServiceDescriptor<I, O> descriptor) {
        super(descriptor);
    }

    protected abstract O execute(I request, ExecutionContext context) throws Exception;

    @Override
    public final O invoke(I request, ExecutionContext context) throws Exception {
        return execute(request, context);
    }
}
