package dev.strutwork.messaging;

import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.spi.Event;
import dev.strutwork.core.spi.EventPublisher;
import dev.strutwork.core.spi.TransportHeaders;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListener;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Kafka publisher and consumer. Waits for all in-sync replicas on publish. On consume, system failures are
 * retried with backoff, then the record goes to the topic's dead letter topic; business failures go there at once.
 */
public final class KafkaEventBus implements EventPublisher, AutoCloseable {

    /**
     * @param properties extra client properties, for example TLS and SASL settings
     */
    public record Settings(String bootstrapServers, String groupId, int concurrency, int maxAttempts, Duration retryDelay,
                           Duration publishTimeout, Map<String, String> properties) {

        @Override
        public String toString() {
            return "Settings[bootstrapServers=" + bootstrapServers + ", groupId=" + groupId + "]";
        }
    }

    private final Settings settings;
    private final JsonMapper mapper;
    private final DefaultKafkaProducerFactory<String, byte[]> producers;
    private final KafkaTemplate<String, byte[]> template;
    private ConcurrentMessageListenerContainer<String, byte[]> container;

    public KafkaEventBus(Settings settings, JsonMapper mapper) {
        this.settings = settings;
        this.mapper = mapper;
        Map<String, Object> config = base();
        config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
        config.put(ProducerConfig.ACKS_CONFIG, "all");
        config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        config.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, settings.publishTimeout().toMillis());
        this.producers = new DefaultKafkaProducerFactory<>(config);
        this.template = new KafkaTemplate<>(producers);
    }

    @Override
    public void publish(Event event) {
        ProducerRecord<String, byte[]> message = new ProducerRecord<>(event.topic(), event.key(), mapper.writeValueAsBytes(event.payload()));
        message.headers().add(TransportHeaders.TRACE_ID, event.traceId().getBytes(StandardCharsets.UTF_8));
        try {
            template.send(message).get(settings.publishTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw failure(e);
        } catch (ExecutionException | TimeoutException | org.springframework.kafka.KafkaException e) {
            throw failure(e);
        }
    }

    public synchronized void start(EventConsumer consumer) {
        if (consumer.topics().isEmpty()) {
            return;
        }
        Map<String, Object> config = base();
        config.put(ConsumerConfig.GROUP_ID_CONFIG, settings.groupId());
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        ContainerProperties properties = new ContainerProperties(consumer.topics().toArray(String[]::new));
        properties.setAckMode(ContainerProperties.AckMode.RECORD);
        properties.setMessageListener((MessageListener<String, byte[]>) message -> consumer.accept(toEvent(message)));

        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(settings.maxAttempts() - 1);
        backOff.setInitialInterval(settings.retryDelay().toMillis());
        DefaultErrorHandler errors = new DefaultErrorHandler(new DeadLetterPublishingRecoverer(template), backOff);
        errors.addNotRetryableExceptions(BusinessException.class);

        container = new ConcurrentMessageListenerContainer<>(new DefaultKafkaConsumerFactory<>(config), properties);
        container.setConcurrency(settings.concurrency());
        container.setCommonErrorHandler(errors);
        container.setBeanName("strutwork-events");
        container.start();
    }

    private Event toEvent(ConsumerRecord<String, byte[]> message) {
        Header trace = message.headers().lastHeader(TransportHeaders.TRACE_ID);
        try {
            return new Event(message.topic(), message.key(), trace == null ? null : new String(trace.value(), StandardCharsets.UTF_8),
                    message.value() == null ? mapper.nullNode() : mapper.readTree(message.value()));
        } catch (JacksonException e) {
            throw BusinessException.invalid("The event is not valid JSON");
        }
    }

    private Map<String, Object> base() {
        Map<String, Object> config = new HashMap<>(settings.properties());
        config.put("bootstrap.servers", settings.bootstrapServers());
        return config;
    }

    private static SystemException failure(Exception cause) {
        return new SystemException(Outcome.DOWNSTREAM_ERROR, "EVENT_NOT_PUBLISHED", "The event could not be published", cause);
    }

    /** Stops consuming; publishing continues to work until {@link #close}. */
    public synchronized void stop() {
        if (container != null) {
            container.stop();
        }
    }

    @Override
    public void close() {
        stop();
        producers.destroy();
    }
}
