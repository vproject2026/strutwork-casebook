package dev.strutwork.core.engine;

import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.service.StrutService;
import java.util.Collection;
import java.util.Map;
import java.util.TreeMap;

/**
 * All services hosted by this application. Filled once at startup, after construction,
 * because orchestrations are themselves services that look up other services.
 */
public final class ServiceRegistry {

    private volatile Map<String, StrutService<?, ?>> services = Map.of();

    public void register(Collection<? extends StrutService<?, ?>> all) {
        Map<String, StrutService<?, ?>> byId = new TreeMap<>();
        for (StrutService<?, ?> service : all) {
            if (byId.putIfAbsent(service.descriptor().id(), service) != null) {
                throw new IllegalStateException("Duplicate service id: " + service.descriptor().id());
            }
        }
        for (StrutService<?, ?> service : all) {
            service.descriptor().embeddedIn().ifPresent(outer -> {
                if (!byId.containsKey(outer)) {
                    throw new IllegalStateException(service.descriptor().id() + " is embedded in unknown service " + outer);
                }
                if (service.descriptor().toolDescription().isPresent() && !byId.get(outer).descriptor().readOnly()) {
                    throw new IllegalStateException(service.descriptor().id() + " is a tool, so " + outer + " must be read-only too");
                }
            });
        }
        services = Map.copyOf(byId);
    }

    public Collection<StrutService<?, ?>> all() {
        return services.values();
    }

    public boolean contains(String id) {
        return services.containsKey(id);
    }

    public StrutService<?, ?> require(String id) {
        StrutService<?, ?> service = id == null ? null : services.get(id);
        if (service == null) {
            throw BusinessException.notFound("UNKNOWN_SERVICE", "No such service");
        }
        return service;
    }
}
