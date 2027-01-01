package dev.strutwork.boot;

import dev.strutwork.core.engine.ServiceDispatcher;
import dev.strutwork.core.engine.ServiceRegistry;
import dev.strutwork.core.logging.StructuredLogger;
import dev.strutwork.core.service.IntegrationGateway;
import dev.strutwork.core.spi.EventPublisher;
import dev.strutwork.core.spi.IntegrationAdapter;
import dev.strutwork.core.spi.Masker;
import dev.strutwork.core.spi.RemoteTarget;
import dev.strutwork.core.spi.RemoteTransport;
import dev.strutwork.core.spi.ResilienceGuard;
import dev.strutwork.core.spi.RunJournal;
import dev.strutwork.integration.RestAdapter;
import dev.strutwork.integration.RestRemoteTransport;
import dev.strutwork.integration.StubAdapter;
import dev.strutwork.orchestration.EventInvoker;
import dev.strutwork.orchestration.ExternalInvoker;
import dev.strutwork.orchestration.LocalInvoker;
import dev.strutwork.orchestration.Orchestration;
import dev.strutwork.orchestration.OrchestrationEngine;
import dev.strutwork.orchestration.OrchestrationParser;
import dev.strutwork.orchestration.ProtocolInvoker;
import dev.strutwork.orchestration.RemoteInvoker;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;
import tools.jackson.core.type.TypeReference;

/** Outbound side: adapters, calls to other STRUTWORK applications, and orchestrations. */
@AutoConfiguration
public class StrutworkOrchestrationAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(name = "strutworkHttpClient")
    HttpClient strutworkHttpClient() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Bean
    RestRemoteTransport strutworkRestRemoteTransport(HttpClient strutworkHttpClient, StrutworkJson json) {
        return new RestRemoteTransport(strutworkHttpClient, json.mapper());
    }

    /** Adapters from configuration plus any the application registers as beans. */
    @Bean
    @ConditionalOnMissingBean
    IntegrationGateway strutworkIntegrationGateway(StrutworkProperties properties, ObjectProvider<IntegrationAdapter> custom, ResilienceGuard guard,
                                            HttpClient strutworkHttpClient, StrutworkJson json, ResourcePatternResolver resources) {
        List<IntegrationAdapter> adapters = new ArrayList<>(custom.stream().toList());
        properties.adapters().forEach((id, adapter) -> adapters.add(switch (adapter.type()) {
            case REST -> new RestAdapter(id, require(adapter.url(), "strutwork.adapters." + id + ".url"), adapter.headers(), strutworkHttpClient, json.mapper());
            case STUB -> new StubAdapter(id, rules(resources.getResource(require(adapter.stubs(), "strutwork.adapters." + id + ".stubs")), json));
        }));
        return new IntegrationGateway(adapters, guard);
    }

    @Bean
    LocalInvoker strutworkLocalInvoker(ServiceDispatcher dispatcher, ServiceRegistry registry) {
        return new LocalInvoker(dispatcher, registry);
    }

    @Bean
    ExternalInvoker strutworkExternalInvoker(IntegrationGateway gateway) {
        return new ExternalInvoker(gateway);
    }

    @Bean
    RemoteInvoker strutworkRemoteInvoker(StrutworkProperties properties, List<RemoteTransport> transports, ResilienceGuard guard) {
        Map<String, RemoteTransport> byName = transports.stream().collect(Collectors.toMap(RemoteTransport::name, Function.identity()));
        Map<String, RemoteInvoker.Route> routes = new HashMap<>();
        properties.remotes().forEach((name, remote) -> {
            RemoteTransport transport = byName.get(remote.transport());
            if (transport == null) {
                throw new IllegalStateException("strutwork.remotes." + name + " uses transport '" + remote.transport() + "', which is not on the classpath");
            }
            routes.put(name, new RemoteInvoker.Route(new RemoteTarget(name, require(remote.address(), "strutwork.remotes." + name + ".address"),
                    remote.credential(), remote.plaintext(), remote.forwardUser()), transport));
        });
        return new RemoteInvoker(routes, guard);
    }

    @Bean
    @ConditionalOnMissingBean
    OrchestrationEngine strutworkOrchestrationEngine(StrutworkProperties properties, ObjectProvider<ProtocolInvoker> invokers,
                                              ObjectProvider<EventPublisher> publisher, ObjectProvider<RunJournal> journal, StrutworkJson json, Masker masker,
                                              ResourcePatternResolver resources) throws IOException {
        List<ProtocolInvoker> all = new ArrayList<>(invokers.stream().toList());
        publisher.ifAvailable(events -> all.add(new EventInvoker(events)));
        OrchestrationParser parser = new OrchestrationParser();
        List<Orchestration> definitions = new ArrayList<>();
        for (Resource resource : resources.getResources(properties.orchestration().locations())) {
            try (InputStream in = resource.getInputStream()) {
                definitions.add(parser.parse(in, resource.getDescription()));
            }
        }
        return new OrchestrationEngine(definitions, all, json.mapper(), new StructuredLogger(OrchestrationEngine.class, masker),
                properties.orchestration().compensationBudget(), journal.getIfAvailable());
    }

    /**
     * A run counts as abandoned once its own time budget and its compensation's budget have both passed,
     * so a run still in progress on another instance is left alone.
     */
    @Bean
    SmartLifecycle strutworkOrchestrationRecovery(OrchestrationEngine engine, StrutworkProperties properties, Masker masker) {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("strutwork-recovery").factory());
        StructuredLogger log = new StructuredLogger(OrchestrationEngine.class, masker);
        Duration age = properties.endpoint().maxBudget().plus(properties.orchestration().compensationBudget()).plusSeconds(1);
        long interval = properties.orchestration().recoveryInterval().toMillis();
        return new StrutworkLifecycle(() -> scheduler.scheduleWithFixedDelay(() -> {
            try {
                engine.recover(Instant.now().minus(age));
            } catch (RuntimeException e) {
                log.error("orchestration.recovery_failed", e);
            }
        }, interval, interval, TimeUnit.MILLISECONDS), scheduler::shutdown);
    }

    private static List<StubAdapter.Rule> rules(Resource resource, StrutworkJson json) {
        try (InputStream in = resource.getInputStream()) {
            return json.mapper().readValue(in, new TypeReference<List<StubAdapter.Rule>>() {
            });
        } catch (IOException e) {
            throw new IllegalStateException("Stub rules could not be read: " + resource.getDescription(), e);
        }
    }

    static String require(String value, String property) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(property + " is required");
        }
        return value;
    }
}
