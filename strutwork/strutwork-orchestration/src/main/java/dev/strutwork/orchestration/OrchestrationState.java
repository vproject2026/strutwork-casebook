package dev.strutwork.orchestration;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.orchestration.Orchestration.Mapping;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Data available to mappings: {@code request}, {@code steps.<id>}, and {@code context} with
 * {@code executionId} (unique per run), {@code traceId} and {@code userId}.
 */
final class OrchestrationState {

    private final JsonMapper mapper;
    private final JsonNode request;
    private final ObjectNode context;
    private final Map<String, JsonNode> steps = new ConcurrentHashMap<>();

    OrchestrationState(JsonMapper mapper, JsonNode request, String executionId, ExecutionContext execution) {
        this.mapper = mapper;
        this.request = request;
        this.context = mapper.createObjectNode()
                .put("executionId", executionId)
                .put("traceId", execution.traceId())
                .put("userId", execution.userId());
    }

    String executionId() {
        return context.get("executionId").stringValue();
    }

    void complete(String stepId, JsonNode result) {
        if (result != null) {
            steps.put(stepId, result);
        }
    }

    /** Null when nothing exists at the path. */
    JsonNode read(String path) {
        String[] parts = path.split("\\.");
        int next = 1;
        JsonNode node = switch (parts[0]) {
            case "request" -> request;
            case "context" -> context;
            case "steps" -> {
                next = 2;
                yield parts.length < 2 ? null : steps.get(parts[1]);
            }
            default -> throw new IllegalStateException("Mapping path must start with request, steps or context: " + path);
        };
        for (int i = next; node != null && i < parts.length; i++) {
            node = node.isArray() && parts[i].chars().allMatch(Character::isDigit)
                    ? node.get(Integer.parseInt(parts[i])) : node.get(parts[i]);
        }
        return node;
    }

    /** Sources that do not exist are left out, so the receiving service's own validation reports them. */
    ObjectNode build(List<Mapping> mappings) {
        ObjectNode result = mapper.createObjectNode();
        for (Mapping mapping : mappings) {
            JsonNode value = mapping.from() == null ? mapper.getNodeFactory().stringNode(mapping.value()) : read(mapping.from());
            if (value != null) {
                String[] parts = mapping.to().split("\\.");
                ObjectNode parent = result;
                for (int i = 0; i < parts.length - 1; i++) {
                    parent = parent.get(parts[i]) instanceof ObjectNode child ? child : parent.putObject(parts[i]);
                }
                parent.set(parts[parts.length - 1], value);
            }
        }
        return result;
    }
}
