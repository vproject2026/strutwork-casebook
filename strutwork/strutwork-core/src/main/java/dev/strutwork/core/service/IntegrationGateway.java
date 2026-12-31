package dev.strutwork.core.service;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.spi.AdapterRequest;
import dev.strutwork.core.spi.AdapterResponse;
import dev.strutwork.core.spi.IntegrationAdapter;
import dev.strutwork.core.spi.ResilienceGuard;
import java.util.Collection;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Finds an adapter by id and calls it under that adapter's resilience policy. */
public final class IntegrationGateway {

    private final Map<String, IntegrationAdapter> adapters;
    private final ResilienceGuard guard;

    public IntegrationGateway(Collection<IntegrationAdapter> adapters, ResilienceGuard guard) {
        this.adapters = adapters.stream().collect(Collectors.toUnmodifiableMap(IntegrationAdapter::id, Function.identity()));
        this.guard = guard;
    }

    public AdapterResponse call(String adapterId, AdapterRequest request, ExecutionContext context) {
        IntegrationAdapter adapter = require(adapterId);
        ResilienceGuard.CallMode mode = request.isIdempotent()
                ? ResilienceGuard.CallMode.IDEMPOTENT : ResilienceGuard.CallMode.SINGLE_ATTEMPT;
        return guard.call(adapterId, mode, context, () -> adapter.exchange(request, context));
    }

    public IntegrationAdapter require(String adapterId) {
        IntegrationAdapter adapter = adapters.get(adapterId);
        if (adapter == null) {
            throw new IllegalStateException("Integration adapter is not configured: " + adapterId);
        }
        return adapter;
    }
}
