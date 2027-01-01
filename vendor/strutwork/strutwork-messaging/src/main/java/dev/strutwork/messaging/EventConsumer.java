package dev.strutwork.messaging;

import dev.strutwork.core.engine.ServiceEntryPoint;
import dev.strutwork.core.engine.ServiceRegistry;
import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.error.StrutworkExceptions;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.model.Principal;
import dev.strutwork.core.model.RawRequest;
import dev.strutwork.core.spi.Event;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Hands events to the common endpoint. Throws a business exception for events that can never succeed
 * and a system exception for those worth retrying. Delivery is at least once, so services must tolerate repeats.
 */
public final class EventConsumer {

    private final Map<String, EventBinding> bindings;
    private final ServiceEntryPoint endpoint;
    private final JsonMapper mapper;

    public EventConsumer(List<EventBinding> bindings, ServiceEntryPoint endpoint, JsonMapper mapper) {
        this.bindings = bindings.stream().collect(Collectors.toUnmodifiableMap(EventBinding::topic, Function.identity()));
        this.endpoint = endpoint;
        this.mapper = mapper;
    }

    public Set<String> topics() {
        return bindings.keySet();
    }

    public void verify(ServiceRegistry registry) {
        bindings.values().forEach(binding -> {
            if (!registry.contains(binding.serviceId())) {
                throw new IllegalStateException("Topic " + binding.topic() + " is bound to unknown service " + binding.serviceId());
            }
        });
    }

    public void accept(Event event) {
        EventBinding binding = bindings.get(event.topic());
        if (binding == null) {
            throw new BusinessException("NO_BINDING", "No service is bound to topic " + event.topic());
        }
        ServiceResponse<JsonNode> response = endpoint.handle(new RawRequest(binding.serviceId(), "event",
                mapper.writeValueAsBytes(event.payload()), event.traceId(), null,
                new Principal(binding.principal(), binding.roles()), false, null));
        if (!response.status().isSuccess()) {
            throw StrutworkExceptions.fromResponse(response);
        }
    }
}
