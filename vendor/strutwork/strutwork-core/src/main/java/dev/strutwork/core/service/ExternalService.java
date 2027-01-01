package dev.strutwork.core.service;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.spi.AdapterRequest;
import dev.strutwork.core.spi.AdapterResponse;

/** Family for services that translate to and from one external system. */
public abstract class ExternalService<I, O> extends StrutService<I, O> {

    private final IntegrationGateway gateway;
    private final String adapterId;

    protected ExternalService(ServiceDescriptor<I, O> descriptor, IntegrationGateway gateway, String adapterId) {
        super(descriptor);
        this.gateway = gateway;
        this.adapterId = adapterId;
        gateway.require(adapterId);
    }

    protected abstract AdapterRequest toExternal(I request, ExecutionContext context);

    /** Also receives 4xx answers; throw a business exception where one means the request was refused. */
    protected abstract O fromExternal(I request, AdapterResponse response, ExecutionContext context);

    @Override
    public final O invoke(I request, ExecutionContext context) {
        return fromExternal(request, gateway.call(adapterId, toExternal(request, context), context), context);
    }
}
