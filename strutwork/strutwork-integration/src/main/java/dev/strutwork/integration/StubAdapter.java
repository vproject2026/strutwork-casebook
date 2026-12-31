package dev.strutwork.integration;

import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.spi.AdapterRequest;
import dev.strutwork.core.spi.AdapterResponse;
import dev.strutwork.core.spi.IntegrationAdapter;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** Answers from a rule file, for development without the real system. The first matching rule wins. */
public final class StubAdapter implements IntegrationAdapter {

    /**
     * @param when    JSON Pointer to expected value; all must match the request body
     * @param delayMs simulated latency
     */
    public record Rule(String method, String path, Map<String, JsonNode> when, int status, JsonNode body, long delayMs) {
        public Rule {
            when = when == null ? Map.of() : when;
        }

        boolean matches(AdapterRequest request) {
            return method.equals(request.method()) && path.equals(request.path())
                    && when.entrySet().stream().allMatch(e -> request.body() != null
                    && request.body().at(e.getKey()).equals(e.getValue()));
        }
    }

    private final String id;
    private final List<Rule> rules;

    public StubAdapter(String id, List<Rule> rules) {
        this.id = id;
        this.rules = List.copyOf(rules);
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public AdapterResponse exchange(AdapterRequest request, ExecutionContext context) throws InterruptedException {
        Rule rule = rules.stream().filter(r -> r.matches(request)).findFirst().orElseThrow(() ->
                new IllegalStateException("No stub rule in " + id + " for " + request.method() + " " + request.path()));
        if (rule.delayMs() > 0) {
            Thread.sleep(rule.delayMs());
        }
        if (rule.status() >= 500) {
            throw new SystemException(Outcome.DOWNSTREAM_ERROR, "DOWNSTREAM_ERROR", id + " answered with status " + rule.status(), null);
        }
        return new AdapterResponse(rule.status(), rule.body());
    }
}
