package dev.strutwork.messaging;

import dev.strutwork.core.error.StrutworkExceptions;
import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.logging.StructuredLogger;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.spi.Event;
import dev.strutwork.core.spi.EventPublisher;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

/** Single-process bus for development and tests. Events are lost when the process stops. */
public final class InMemoryEventBus implements EventPublisher, AutoCloseable {

    private static final int MAX_DEAD_LETTERS = 1000;

    private final BlockingQueue<Event> queue;
    private final int maxAttempts;
    private final Duration retryDelay;
    private final StructuredLogger log;
    private final Deque<Event> deadLetters = new ArrayDeque<>();
    private volatile EventConsumer consumer;
    private Thread worker;

    public InMemoryEventBus(int capacity, int maxAttempts, Duration retryDelay, StructuredLogger log) {
        this.queue = new ArrayBlockingQueue<>(capacity);
        this.maxAttempts = maxAttempts;
        this.retryDelay = retryDelay;
        this.log = log;
    }

    @Override
    public void publish(Event event) {
        if (!queue.offer(event)) {
            throw new SystemException(Outcome.OVERLOADED, "OVERLOADED", "The event queue is full", null);
        }
    }

    public synchronized void start(EventConsumer target) {
        consumer = target;
        worker = Thread.ofVirtual().name("strutwork-events").start(this::drain);
    }

    public List<Event> deadLetters() {
        synchronized (deadLetters) {
            return List.copyOf(deadLetters);
        }
    }

    private void drain() {
        try {
            while (true) {
                Event event = queue.take();
                if (consumer.topics().contains(event.topic())) {
                    deliver(event);
                } else {
                    log.debug("event.unbound", "topic", event.topic());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void deliver(Event event) throws InterruptedException {
        for (int attempt = 1; ; attempt++) {
            try {
                consumer.accept(event);
                return;
            } catch (RuntimeException e) {
                if (attempt >= maxAttempts || !StrutworkExceptions.from(e).status().isSystemFailure()) {
                    log.error("event.dead_lettered", e, "topic", event.topic(), "attempts", attempt);
                    synchronized (deadLetters) {
                        if (deadLetters.size() == MAX_DEAD_LETTERS) {
                            deadLetters.removeFirst();
                        }
                        deadLetters.addLast(event);
                    }
                    return;
                }
                Thread.sleep(retryDelay.multipliedBy(1L << (attempt - 1)));
            }
        }
    }

    @Override
    public synchronized void close() {
        if (worker != null) {
            worker.interrupt();
        }
    }
}
