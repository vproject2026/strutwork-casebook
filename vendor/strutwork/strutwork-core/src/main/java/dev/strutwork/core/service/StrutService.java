package dev.strutwork.core.service;

import dev.strutwork.core.model.ExecutionContext;

/**
 * A unit of business functionality. Extend one of the families instead of this class where one fits.
 * Subclasses contain business code only; security, caching, logging and error handling run around them.
 */
public abstract class StrutService<I, O> {

    private final ServiceDescriptor<I, O> descriptor;

    protected StrutService(ServiceDescriptor<I, O> descriptor) {
        this.descriptor = descriptor;
    }

    public final ServiceDescriptor<I, O> descriptor() {
        return descriptor;
    }

    /** Business rules that need more than a schema. Runs before the cache lookup. */
    public void checkRules(I request, ExecutionContext context) {
    }

    /** True when repeating a request with the same idempotency key is safe. Keys are refused otherwise, never ignored. */
    public boolean acceptsIdempotencyKey() {
        return false;
    }

    /** Part of the cache key. Override to ignore fields that do not affect the response. */
    public Object cacheIdentity(I request) {
        return request;
    }

    public abstract O invoke(I request, ExecutionContext context) throws Exception;
}
