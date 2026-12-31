package dev.strutwork.core.spi;

/** Sends an event. Returns once the broker has accepted it, or throws a system exception. */
@FunctionalInterface
public interface EventPublisher {

    void publish(Event event);
}
