package dev.strutwork.orchestration;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.spi.Event;
import dev.strutwork.core.spi.EventPublisher;
import tools.jackson.databind.JsonNode;

/** {@code event}: publishes the input as an event and continues without waiting for consumers. */
public final class EventInvoker implements ProtocolInvoker {

    private final EventPublisher publisher;

    public EventInvoker(EventPublisher publisher) {
        this.publisher = publisher;
    }

    @Override
    public String protocol() {
        return "event";
    }

    @Override
    public JsonNode invoke(Invocation invocation, ExecutionContext context) {
        publisher.publish(new Event(invocation.service(), invocation.key(), context.traceId(), invocation.input()));
        return null;
    }

    @Override
    public void verify(Invocation invocation) {
        // Topics are created by the broker or its operators, so there is nothing to check here.
    }
}
