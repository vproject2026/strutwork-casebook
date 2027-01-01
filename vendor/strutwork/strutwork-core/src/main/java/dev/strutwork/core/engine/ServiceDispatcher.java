package dev.strutwork.core.engine;

import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.error.StrutworkExceptions;
import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.logging.StructuredLogger;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.service.StrutService;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Converts JSON to the service's types and runs its lifecycle. Shared by transports and local orchestration. */
public final class ServiceDispatcher {

    private static final int MAX_DEPTH = 16;

    private final ServiceRegistry registry;
    private final ServiceLifecycle lifecycle;
    private final JsonMapper mapper;
    private final StructuredLogger log;

    public ServiceDispatcher(ServiceRegistry registry, ServiceLifecycle lifecycle, JsonMapper mapper, StructuredLogger log) {
        this.registry = registry;
        this.lifecycle = lifecycle;
        this.mapper = mapper;
        this.log = log;
    }

    public ServiceResponse<JsonNode> dispatch(String serviceId, JsonNode body, ExecutionContext context) {
        try {
            if (context.depth() > MAX_DEPTH) {
                throw new SystemException(Outcome.SYSTEM_ERROR, "CALL_DEPTH_EXCEEDED", "Services call each other in a cycle", null);
            }
            return run(registry.require(serviceId), body, context);
        } catch (RuntimeException e) {
            if (StrutworkExceptions.from(e).status().isSystemFailure()) {
                log.error("dispatch.failure", e, "service", serviceId);
            }
            return StrutworkExceptions.toResponse(serviceId, context.traceId(), e);
        }
    }

    private <I, O> ServiceResponse<JsonNode> run(StrutService<I, O> service, JsonNode body, ExecutionContext caller) {
        boolean readOnly = service.descriptor().readOnly();
        if (caller.readOnly() && !readOnly) {
            throw new BusinessException(Outcome.FORBIDDEN, "READ_ONLY", "A read-only request may not use " + service.descriptor().id());
        }
        ExecutionContext context = readOnly ? caller.asReadOnly() : caller;
        I request;
        try {
            request = mapper.treeToValue(body, service.descriptor().requestType());
        } catch (JacksonException e) {
            throw BusinessException.invalid("The request does not match the expected structure");
        }
        if (request == null) {
            throw BusinessException.invalid("A request body is required");
        }
        ServiceResponse<O> response = lifecycle.execute(service, request, context);
        JsonNode result = response.body() == null ? null : mapper.valueToTree(response.body());
        return new ServiceResponse<>(response.head(), result, response.meta());
    }
}
