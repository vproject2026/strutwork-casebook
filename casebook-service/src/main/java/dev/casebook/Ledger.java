package dev.casebook;

import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.service.IntegrationGateway;
import dev.strutwork.core.spi.AdapterRequest;
import dev.strutwork.core.spi.AdapterResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads and writes boards. Every call can be repeated: reads by nature, writes because they carry a key. */
@Component
class Ledger {

    private final IntegrationGateway gateway;
    private final JsonMapper mapper = JsonMapper.shared();

    Ledger(IntegrationGateway gateway) {
        this.gateway = gateway;
    }

    /** Creates the board if it does not exist; an existing board is left as it is. */
    void open(String board, String task, List<String> constraints, ExecutionContext context) {
        require(call("bb_open", Map.of("id", board, "task", task, "constraints", constraints, "tags", List.of("casebook")), context));
    }

    Optional<Board> read(String board, ExecutionContext context) {
        AdapterResponse response = call("bb_packet", Map.of("blackboard_id", board), context);
        if (response.status() == 404) {
            return Optional.empty();
        }
        JsonNode snapshot = require(response).path("snapshot");
        List<Board.Item> records = new ArrayList<>();
        for (JsonNode node : snapshot.path("records")) {
            records.add(new Board.Item(text(node, "id"), text(node, "type"), text(node, "status"), text(node, "content"), text(node, "standing"),
                    texts(node, "anchors"), texts(node, "target_ids"), texts(node, "closure_basis"),
                    text(node.path("provenance"), "source_id"), text(node.path("provenance"), "quote")));
        }
        return Optional.of(new Board(snapshot.path("revision").asInt(), List.copyOf(records)));
    }

    /** Compares every quote with the evidence file it came from. Returns record id to {@code verified}, {@code failed} or {@code declared}. */
    Map<String, String> verify(String board, ExecutionContext context) {
        Map<String, String> results = new TreeMap<>();
        for (JsonNode node : require(call("bb_check", Map.of("blackboard_id", board), context)).path("evidence")) {
            results.put(text(node, "record_id"), text(node, "grounding"));
        }
        return results;
    }

    /** @return id of the record that was created or changed */
    String write(String board, String key, Map<String, Object> fields, ExecutionContext context) {
        Map<String, Object> arguments = new TreeMap<>(fields);
        arguments.put("blackboard_id", board);
        arguments.put("idempotency_key", key);
        return text(require(call("bb_record", arguments, context)), "record_id");
    }

    private AdapterResponse call(String tool, Map<String, Object> arguments, ExecutionContext context) {
        String key = String.valueOf(arguments.getOrDefault("idempotency_key", tool));
        return gateway.call(BlackboardAdapter.ID, AdapterRequest.post(tool, mapper.valueToTree(arguments), key), context);
    }

    private static JsonNode require(AdapterResponse response) {
        if (!response.isSuccess()) {
            JsonNode error = response.body().path("error");
            throw new SystemException(Outcome.SYSTEM_ERROR, "BLACKBOARD_REFUSED",
                    "The blackboard refused the call: " + error.path("code").asString("") + " " + error.path("message").asString(""), null);
        }
        return response.body();
    }

    private static String text(JsonNode node, String field) {
        return node.path(field).asString("");
    }

    private static List<String> texts(JsonNode node, String field) {
        List<String> values = new ArrayList<>();
        node.path(field).forEach(value -> values.add(value.asString()));
        return List.copyOf(values);
    }
}
