package dev.strutwork.boot;

import dev.strutwork.core.engine.ServiceEntryPoint;
import dev.strutwork.core.engine.ServiceRegistry;
import dev.strutwork.core.logging.StructuredLogger;
import dev.strutwork.core.spi.Masker;
import dev.strutwork.messaging.EventBinding;
import dev.strutwork.messaging.EventConsumer;
import dev.strutwork.messaging.InMemoryEventBus;
import dev.strutwork.messaging.KafkaEventBus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;

@AutoConfiguration
@ConditionalOnClass(EventConsumer.class)
public class StrutworkMessagingAutoConfiguration {

    @Bean
    EventConsumer strutworkEventConsumer(StrutworkProperties properties, ServiceEntryPoint endpoint, StrutworkJson json) {
        return new EventConsumer(properties.messaging().bindings().stream()
                .map(b -> new EventBinding(b.topic(), b.service(), b.principal(), b.roles())).toList(), endpoint, json.mapper());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "strutwork.messaging.type", havingValue = "memory", matchIfMissing = true)
    static class InMemory {

        @Bean
        InMemoryEventBus strutworkInMemoryEventBus(StrutworkProperties properties, Masker masker) {
            StrutworkProperties.Messaging m = properties.messaging();
            return new InMemoryEventBus(m.memoryCapacity(), m.maxAttempts(), m.retryDelay(), new StructuredLogger(InMemoryEventBus.class, masker));
        }

        @Bean
        SmartLifecycle strutworkInMemoryEventLifecycle(InMemoryEventBus bus, EventConsumer consumer, ServiceRegistry registry) {
            return new StrutworkLifecycle(() -> {
                consumer.verify(registry);
                bus.start(consumer);
            }, bus::close);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(KafkaTemplate.class)
    @ConditionalOnProperty(name = "strutwork.messaging.type", havingValue = "kafka")
    static class Kafka {

        @Bean
        KafkaEventBus strutworkKafkaEventBus(StrutworkProperties properties, StrutworkJson json, @Value("${spring.application.name:strutwork}") String application) {
            StrutworkProperties.Messaging m = properties.messaging();
            String group = m.kafka().groupId() == null ? application : m.kafka().groupId();
            return new KafkaEventBus(new KafkaEventBus.Settings(StrutworkOrchestrationAutoConfiguration.require(m.kafka().bootstrapServers(),
                    "strutwork.messaging.kafka.bootstrap-servers"), group, m.kafka().concurrency(), m.maxAttempts(), m.retryDelay(),
                    m.kafka().publishTimeout(), m.kafka().properties()), json.mapper());
        }

        @Bean
        SmartLifecycle strutworkKafkaEventLifecycle(KafkaEventBus bus, EventConsumer consumer, ServiceRegistry registry) {
            return new StrutworkLifecycle(() -> {
                consumer.verify(registry);
                bus.start(consumer);
            }, bus::stop);
        }
    }
}
