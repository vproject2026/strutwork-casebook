package dev.strutwork.orchestration;

import dev.strutwork.core.engine.ServiceDispatcher;
import dev.strutwork.core.engine.ServiceRegistry;
import dev.strutwork.core.error.StrutworkExceptions;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.ServiceResponse;
import tools.jackson.databind.JsonNode;

/** {@code local}: a service in the same application. {@code $inner$} means the embedded inner service. */
public final class LocalInvoker implements ProtocolInvoker {

    static final String EMBEDDED = "$inner$";

    private final ServiceDispatcher dispatcher;
    private final ServiceRegistry registry;

    public LocalInvoker(ServiceDispatcher dispatcher, ServiceRegistry registry) {
        this.dispatcher = dispatcher;
        this.registry = registry;
    }

    @Override
    public String protocol() {
        return "local";
    }

    @Override
    public JsonNode invoke(Invocation invocation, ExecutionContext context) {
        String service = invocation.service();
        ExecutionContext nested = context.nested();
        if (EMBEDDED.equals(service)) {
            if (context.embeddedService() == null) {
                throw new IllegalStateException("$inner$ was used but no inner service was called");
            }
            service = context.embeddedService();
            nested = nested.withEmbeddedService(null);
        }
        ServiceResponse<JsonNode> response = dispatcher.dispatch(service, invocation.input(), nested);
        if (!response.status().isSuccess()) {
            throw StrutworkExceptions.fromResponse(response);
        }
        return response.body();
    }

    @Override
    public void verify(Invocation invocation) {
        if (!EMBEDDED.equals(invocation.service()) && !registry.contains(invocation.service())) {
            throw new IllegalStateException("unknown local service " + invocation.service());
        }
    }
}
