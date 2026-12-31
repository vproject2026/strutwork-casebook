package dev.strutwork.orchestration;

import dev.strutwork.core.model.ExecutionContext;
import tools.jackson.databind.JsonNode;

/** Carries out calls for one protocol name. Register a bean of this type to add a protocol. */
public interface ProtocolInvoker {

    String protocol();

    /** Returns the result body, or throws an STRUTWORK exception. */
    JsonNode invoke(Invocation invocation, ExecutionContext context);

    /** Called at startup; throw to stop the application when a call can never succeed. */
    void verify(Invocation invocation);

    /** One call with its input already mapped. During verification {@code input} is null. */
    record Invocation(String service, String target, String key, boolean idempotent, JsonNode input) {
    }
}
