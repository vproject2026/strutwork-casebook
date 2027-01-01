package dev.casebook;

import dev.casebook.CasebookSettings.SystemSettings;
import dev.strutwork.core.error.StrutworkException;
import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.service.IntegrationGateway;
import dev.strutwork.core.spi.AdapterRequest;
import dev.strutwork.core.spi.AdapterResponse;
import dev.strutwork.core.spi.IntegrationAdapter;
import dev.strutwork.core.spi.ResilienceGuard;
import dev.strutwork.integration.RestAdapter;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JsonPointer;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Asks every configured system about one reference, all at once. Each has its own time limit and circuit breaker, so an outage
 * of one never closes the way to the others.
 *
 * <p>Only the configured fields are kept. An answer that cannot be read with certainty counts as no answer, never as "no record".
 */
@Component
class SourceSystems {

    private static final Logger LOG = LoggerFactory.getLogger(SourceSystems.class);

    private final List<SystemSettings> systems;
    private final IntegrationGateway gateway;
    /** Keeps amounts exactly as they were sent: 29.90 stays 29.90. */
    private final JsonMapper mapper = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES).build();

    SourceSystems(CasebookSettings settings, ResilienceGuard guard) {
        this.systems = settings.systems();
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        this.gateway = new IntegrationGateway(systems.stream()
                .<IntegrationAdapter>map(system -> new RestAdapter(system.id(), system.url(), system.headers(), client, mapper)).toList(), guard);
    }

    /** @return facts by system id; a system that did not give a usable answer is missing */
    Map<String, JsonNode> ask(String reference, ExecutionContext context) {
        Map<String, Future<JsonNode>> calls = new LinkedHashMap<>();
        Map<String, JsonNode> answers = new LinkedHashMap<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            systems.forEach(system -> calls.put(system.id(), executor.submit(() -> ask(system, reference, context))));
            for (Map.Entry<String, Future<JsonNode>> call : calls.entrySet()) {
                try {
                    answers.put(call.getKey(), call.getValue().get());
                } catch (ExecutionException e) {
                    if (!(e.getCause() instanceof StrutworkException problem)) {
                        throw new IllegalStateException(e.getCause());
                    }
                    LOG.warn("No usable answer from {}: {}", call.getKey(), problem.getMessage());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SystemException(Outcome.TIMEOUT, "INTERRUPTED", "The investigation was interrupted", e);
        }
        return answers;
    }

    private JsonNode ask(SystemSettings system, String reference, ExecutionContext context) {
        Map<String, String> query = new LinkedHashMap<>();
        system.query().forEach((name, value) -> query.put(name, fill(value, reference)));
        JsonNode body = system.body() == null ? null : mapper.readTree(fill(system.body(), reference));
        AdapterResponse response = gateway.call(system.id(),
                new AdapterRequest(system.method(), fill(system.path(), reference), query, null, body), context);
        return read(system, response);
    }

    static JsonNode read(SystemSettings system, AdapterResponse response) {
        JsonNode body = response.body();
        ObjectNode facts = JsonMapper.shared().createObjectNode();
        if (response.status() == 404 && system.found() == null) {
            if (system.notFoundText() != null && !body.toString().contains(system.notFoundText())) {
                throw unusable(system, "its 404 does not contain \"" + system.notFoundText() + "\"");
            }
            return facts.put("found", false);
        }
        if (!response.isSuccess()) {
            throw unusable(system, "it answered with status " + response.status());
        }
        if (system.found() != null && !isFound(system, body)) {
            return facts.put("found", false);
        }
        facts.put("found", true);
        system.fields().forEach((name, pointer) -> {
            boolean optional = pointer.endsWith("?");
            JsonNode value = body.at(optional ? pointer.substring(0, pointer.length() - 1) : pointer);
            if (value.isContainer() || value.isMissingNode() && !optional) {
                throw unusable(system, "its answer has no single value at " + pointer);
            }
            if (value.isMissingNode()) {
                facts.putNull(name);
            } else {
                facts.set(name, value);
            }
        });
        return facts;
    }

    private static boolean isFound(SystemSettings system, JsonNode body) {
        JsonPointer pointer = JsonPointer.compile(system.found());
        JsonNode value = body.at(pointer);
        // Past the end of a list means "none". Missing anywhere else means the answer is not the one we expect.
        if (value.isMissingNode() && !body.at(pointer.head()).isArray()) {
            throw unusable(system, "its answer has nothing at " + system.found());
        }
        return !value.isMissingNode() && !value.isNull() && !(value.isBoolean() && !value.booleanValue());
    }

    private static String fill(String template, String reference) {
        return template.replace("{reference}", reference);
    }

    private static SystemException unusable(SystemSettings system, String reason) {
        return new SystemException(Outcome.DOWNSTREAM_ERROR, "UNUSABLE_ANSWER", system.id() + " cannot be read: " + reason, null);
    }
}
