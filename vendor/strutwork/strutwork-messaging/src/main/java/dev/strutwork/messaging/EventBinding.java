package dev.strutwork.messaging;

import java.util.Set;

/** Delivers events from a topic to a service, which runs as the given principal. */
public record EventBinding(String topic, String serviceId, String principal, Set<String> roles) {

    public EventBinding {
        roles = roles == null ? Set.of() : Set.copyOf(roles);
    }
}
