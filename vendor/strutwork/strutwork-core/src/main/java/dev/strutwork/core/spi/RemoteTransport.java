package dev.strutwork.core.spi;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.ServiceResponse;
import tools.jackson.databind.JsonNode;

/** Calls a service hosted by another STRUTWORK application. */
public interface RemoteTransport {

    /** Name used in configuration, for example {@code rest} or {@code grpc}. */
    String name();

    ServiceResponse<JsonNode> call(RemoteTarget target, String serviceId, JsonNode body, ExecutionContext context);
}
