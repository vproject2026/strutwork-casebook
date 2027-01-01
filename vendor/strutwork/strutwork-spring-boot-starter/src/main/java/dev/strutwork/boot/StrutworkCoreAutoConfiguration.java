package dev.strutwork.boot;

import dev.strutwork.cache.InMemoryResponseCache;
import dev.strutwork.core.engine.ApiKeyAuthenticator;
import dev.strutwork.core.engine.AuthorizationInterceptor;
import dev.strutwork.core.engine.CacheInterceptor;
import dev.strutwork.core.engine.ServiceEntryPoint;
import dev.strutwork.core.engine.ServiceDispatcher;
import dev.strutwork.core.engine.ServiceInterceptor;
import dev.strutwork.core.engine.ServiceLifecycle;
import dev.strutwork.core.engine.ServiceRegistry;
import dev.strutwork.core.engine.ValidationInterceptor;
import dev.strutwork.core.logging.StructuredLogger;
import dev.strutwork.core.model.Principal;
import dev.strutwork.core.service.StrutService;
import dev.strutwork.core.spi.Authenticator;
import dev.strutwork.core.spi.CallerLimiter;
import dev.strutwork.core.engine.TokenBucketLimiter;
import dev.strutwork.core.spi.Masker;
import dev.strutwork.core.spi.ResponseRedactor;
import dev.strutwork.core.spi.RequestGuard;
import dev.strutwork.core.spi.ResilienceGuard;
import dev.strutwork.core.spi.ResponseCache;
import dev.strutwork.obfuscation.DefaultMasker;
import dev.strutwork.obfuscation.EncryptedResponseCache;
import dev.strutwork.obfuscation.FieldCipher;
import dev.strutwork.obfuscation.IdObfuscator;
import dev.strutwork.observability.ObservabilityInterceptor;
import dev.strutwork.orchestration.FlowService;
import dev.strutwork.orchestration.OrchestrationEngine;
import dev.strutwork.resilience.DefaultResilienceGuard;
import dev.strutwork.resilience.ResilienceSettings;
import dev.strutwork.validation.JsonSchemaGuard;
import dev.strutwork.validation.MarkupGuard;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.json.JsonMapper;

/** Request path: security, validation, masking, resilience, caching and metrics. Every bean can be replaced. */
@AutoConfiguration
@EnableConfigurationProperties(StrutworkProperties.class)
public class StrutworkCoreAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    StrutworkJson strutworkJson() {
        return new StrutworkJson(JsonMapper.builder().build());
    }

    @Bean
    @ConditionalOnMissingBean
    Masker strutworkMasker(StrutworkProperties properties) {
        return new DefaultMasker(properties.obfuscation().maskNames(), properties.obfuscation().maxLogLength());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty("strutwork.obfuscation.active-key")
    FieldCipher strutworkFieldCipher(StrutworkProperties properties) {
        Map<String, byte[]> keys = properties.obfuscation().keys().entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> decode(e.getValue(), "strutwork.obfuscation.keys." + e.getKey())));
        return new FieldCipher(keys, properties.obfuscation().activeKey());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty("strutwork.obfuscation.id-key")
    IdObfuscator strutworkIdObfuscator(StrutworkProperties properties) {
        return new IdObfuscator(decode(properties.obfuscation().idKey(), "strutwork.obfuscation.id-key"));
    }

    @Bean
    @ConditionalOnMissingBean
    Authenticator strutworkAuthenticator(StrutworkProperties properties) {
        Map<String, Principal> principals = new HashMap<>();
        for (StrutworkProperties.ApiKey key : properties.security().apiKeys()) {
            if (key.sha256() == null) {
                throw new IllegalStateException("The API key of " + key.principal() + " needs a sha256");
            }
            if (!key.sha256().isBlank()
                    && principals.put(key.sha256(), new Principal(key.principal(), key.roles(), key.mayActForUsers())) != null) {
                throw new IllegalStateException("The same API key is configured for two principals");
            }
        }
        return new ApiKeyAuthenticator(principals);
    }

    /** Separate from the log masker, so that replacing one does not weaken the other. */
    @Bean
    @ConditionalOnMissingBean
    ResponseRedactor strutworkResponseRedactor(StrutworkProperties properties) {
        DefaultMasker masker = new DefaultMasker(properties.obfuscation().maskNames(), properties.obfuscation().maxLogLength());
        return masker::redact;
    }

    @Bean
    @ConditionalOnMissingBean
    CallerLimiter strutworkCallerLimiter(StrutworkProperties properties) {
        Map<String, Integer> limits = new HashMap<>();
        properties.security().apiKeys().stream().filter(key -> key.requestsPerMinute() > 0)
                .forEach(key -> limits.merge(key.principal(), key.requestsPerMinute(), Math::min));
        return new TokenBucketLimiter(limits, properties.security().requestsPerMinute());
    }

    @Bean
    @ConditionalOnMissingBean
    JsonSchemaGuard strutworkJsonSchemaGuard() {
        return new JsonSchemaGuard();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "strutwork.validation.reject-markup", matchIfMissing = true)
    MarkupGuard strutworkMarkupGuard() {
        return new MarkupGuard();
    }

    @Bean
    @ConditionalOnMissingBean
    ResilienceGuard strutworkResilienceGuard(StrutworkProperties properties, ObjectProvider<MeterRegistry> meters) {
        Map<String, ResilienceSettings.Policy> instances = properties.resilience().instances().entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> policy(e.getValue())));
        MeterRegistry registry = meters.getIfAvailable(SimpleMeterRegistry::new);
        return new DefaultResilienceGuard(new ResilienceSettings(policy(properties.resilience().defaults()), instances),
                (name, isOpen) -> Gauge.builder("strutwork.circuit.open", isOpen, open -> open.getAsBoolean() ? 1 : 0)
                        .tag("name", name).strongReference(true).register(registry));
    }

    /** Reports circuits for operators. Always UP: restarting this application would not repair a dependency. */
    @Bean
    HealthIndicator strutworkCircuitsHealthIndicator(ResilienceGuard guard) {
        return () -> guard instanceof DefaultResilienceGuard standard
                ? Health.up().withDetails(standard.circuitStates()).build() : Health.up().build();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "strutwork.cache.store", havingValue = "memory", matchIfMissing = true)
    ResponseCache strutworkInMemoryCache(StrutworkProperties properties, ObjectProvider<FieldCipher> cipher) {
        return maybeEncrypt(new InMemoryResponseCache(properties.cache().memoryMaxBytes()), properties, cipher);
    }

    static ResponseCache maybeEncrypt(ResponseCache cache, StrutworkProperties properties, ObjectProvider<FieldCipher> cipher) {
        if (!properties.cache().encrypt()) {
            return cache;
        }
        FieldCipher available = cipher.getIfAvailable();
        if (available == null) {
            throw new IllegalStateException("strutwork.cache.encrypt needs strutwork.obfuscation.active-key and strutwork.obfuscation.keys");
        }
        return new EncryptedResponseCache(cache, available);
    }

    @Bean
    ObservabilityInterceptor strutworkObservabilityInterceptor(ObjectProvider<MeterRegistry> meters, Masker masker) {
        return new ObservabilityInterceptor(meters.getIfAvailable(SimpleMeterRegistry::new), new StructuredLogger(ObservabilityInterceptor.class, masker));
    }

    @Bean
    AuthorizationInterceptor strutworkAuthorizationInterceptor() {
        return new AuthorizationInterceptor();
    }

    @Bean
    ValidationInterceptor strutworkValidationInterceptor() {
        return new ValidationInterceptor();
    }

    @Bean
    ServiceRegistry strutworkServiceRegistry() {
        return new ServiceRegistry();
    }

    @Bean
    ServiceLifecycle strutworkServiceLifecycle(List<ServiceInterceptor> interceptors, ObjectProvider<ResponseCache> cache, StrutworkJson json, Masker masker) {
        List<ServiceInterceptor> all = new java.util.ArrayList<>(interceptors);
        cache.ifAvailable(store -> all.add(new CacheInterceptor(store, json.mapper(), new StructuredLogger(CacheInterceptor.class, masker))));
        return new ServiceLifecycle(all, new StructuredLogger(ServiceLifecycle.class, masker));
    }

    @Bean
    ServiceDispatcher strutworkServiceDispatcher(ServiceRegistry registry, ServiceLifecycle lifecycle, StrutworkJson json, Masker masker) {
        return new ServiceDispatcher(registry, lifecycle, json.mapper(), new StructuredLogger(ServiceDispatcher.class, masker));
    }

    @Bean
    ServiceEntryPoint strutworkEntryPoint(ServiceRegistry registry, ServiceDispatcher dispatcher, Authenticator authenticator, CallerLimiter limiter,
                          ObjectProvider<RequestGuard> guards, StrutworkJson json, Masker masker, StrutworkProperties properties) {
        return new ServiceEntryPoint(registry, dispatcher, authenticator, limiter, guards.orderedStream().toList(), json.mapper(),
                new StructuredLogger(ServiceEntryPoint.class, masker),
                new ServiceEntryPoint.Settings(properties.endpoint().maxBodyBytes(), properties.endpoint().maxBudget(),
                        properties.endpoint().maxConcurrent()));
    }

    /** Registers all services, then checks everything that would otherwise fail on first use. */
    @Bean
    SmartInitializingSingleton strutworkServiceRegistrar(ServiceRegistry registry, ObjectProvider<StrutService<?, ?>> services,
                                                  OrchestrationEngine engine, JsonSchemaGuard schemas) {
        return () -> {
            List<StrutService<?, ?>> all = services.stream().toList();
            registry.register(all);
            all.forEach(service -> service.descriptor().schema().ifPresent(schemas::load));
            engine.verify(all.stream().filter(FlowService.class::isInstance).map(s -> s.descriptor().id()).toList());
        };
    }

    private static ResilienceSettings.Policy policy(StrutworkProperties.Policy p) {
        return new ResilienceSettings.Policy(p.timeout(), p.maxConcurrent(), p.maxWait(), p.failureRate(), p.window(), p.openFor(),
                p.maxAttempts(), p.retryDelay());
    }

    private static byte[] decode(String base64, String property) {
        try {
            return Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            // The cause is left out because its message can contain part of the key.
            throw new IllegalStateException(property + " is not valid base64");
        }
    }
}
