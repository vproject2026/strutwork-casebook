package dev.strutwork.messaging;

import dev.strutwork.core.engine.ServiceEntryPoint;
import dev.strutwork.core.engine.ServiceDispatcher;
import dev.strutwork.core.engine.ServiceLifecycle;
import dev.strutwork.core.engine.ServiceRegistry;
import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.logging.StructuredLogger;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.service.LogicService;
import dev.strutwork.core.service.ServiceDescriptor;
import dev.strutwork.core.spi.Event;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.apache.kafka.clients.consumer.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventBusTest {

    private final JsonMapper mapper = JsonMapper.shared();
    private final StructuredLogger log = new StructuredLogger(EventBusTest.class, String::valueOf);
    private final Queue<String> received = new ConcurrentLinkedQueue<>();
    private final AtomicInteger attempts = new AtomicInteger();
    private final EventConsumer consumer = consumer();

    @Test
    void inMemoryBusRetriesThenDeadLetters() throws Exception {
        try (InMemoryEventBus bus = new InMemoryEventBus(10, 3, Duration.ofMillis(5), log)) {
            bus.start(consumer);
            for (String kind : List.of("ok", "flaky", "rejected", "broken")) {
                bus.publish(event(kind));
            }
            await(() -> bus.deadLetters().size() == 2);
            assertThat(received).containsExactly("ok:trace-ok-0001", "flaky:trace-flaky-0001");
            assertThat(bus.deadLetters()).extracting(e -> e.payload().get("kind").stringValue()).containsExactly("rejected", "broken");
        }
    }

    @Test
    void fullInMemoryQueueRefusesInsteadOfBlocking() {
        try (InMemoryEventBus bus = new InMemoryEventBus(1, 1, Duration.ZERO, log)) {
            bus.publish(event("ok"));
            assertThatThrownBy(() -> bus.publish(event("ok"))).isInstanceOf(SystemException.class);
        }
    }

    @Test
    void kafkaBusDeliversRetriesAndDeadLetters() throws Exception {
        EmbeddedKafkaKraftBroker broker = new EmbeddedKafkaKraftBroker(1, 1, "orders", "orders-dlt");
        broker.afterPropertiesSet();
        try (KafkaEventBus bus = new KafkaEventBus(new KafkaEventBus.Settings(broker.getBrokersAsString(), "g", 1, 3,
                Duration.ofMillis(20), Duration.ofSeconds(10), Map.of()), mapper)) {
            bus.start(consumer);
            for (String kind : List.of("ok", "flaky", "rejected")) {
                bus.publish(event(kind));
            }
            await(() -> received.size() == 2);
            assertThat(received).containsExactly("ok:trace-ok-0001", "flaky:trace-flaky-0001");

            Map<String, Object> config = KafkaTestUtils.consumerProps(broker, "dlt", false);
            config.put("auto.offset.reset", "earliest");
            config.put("key.deserializer", org.apache.kafka.common.serialization.StringDeserializer.class);
            config.put("value.deserializer", org.apache.kafka.common.serialization.StringDeserializer.class);
            try (Consumer<String, String> dead = new org.apache.kafka.clients.consumer.KafkaConsumer<>(config)) {
                dead.subscribe(List.of("orders-dlt"));
                assertThat(KafkaTestUtils.getSingleRecord(dead, "orders-dlt", Duration.ofSeconds(20)).value()).contains("rejected");
            }
        } finally {
            broker.destroy();
        }
    }

    private Event event(String kind) {
        return new Event("orders", kind, "trace-" + kind + "-0001", mapper.createObjectNode().put("kind", kind));
    }

    private EventConsumer consumer() {
        // Not exposed: only an event binding can reach it.
        var service = new LogicService<JsonNode, String>(ServiceDescriptor.of("t.events", JsonNode.class, String.class).build()) {
            @Override
            protected String execute(JsonNode request, ExecutionContext context) {
                String kind = request.get("kind").stringValue();
                if (kind.equals("rejected")) {
                    throw new BusinessException("NO", "no");
                }
                if (kind.equals("broken") || kind.equals("flaky") && attempts.incrementAndGet() < 3) {
                    throw new SystemException(Outcome.SYSTEM_ERROR, "DOWN", "down", null);
                }
                received.add(kind + ":" + context.traceId());
                return kind;
            }
        };
        ServiceRegistry registry = new ServiceRegistry();
        registry.register(List.of(service));
        ServiceDispatcher dispatcher = new ServiceDispatcher(registry, new ServiceLifecycle(List.of(), log), mapper, log);
        ServiceEntryPoint endpoint = new ServiceEntryPoint(registry, dispatcher, c -> Optional.empty(), List.of(), mapper, log,
                new ServiceEntryPoint.Settings(10_000, Duration.ofSeconds(5), 10));
        return new EventConsumer(List.of(new EventBinding("orders", "t.events", "events", null)), endpoint, mapper);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 400 && !condition.getAsBoolean(); i++) {
            Thread.sleep(50);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
