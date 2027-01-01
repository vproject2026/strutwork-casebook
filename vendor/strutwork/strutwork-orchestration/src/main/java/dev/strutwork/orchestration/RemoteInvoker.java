package dev.strutwork.orchestration;

import dev.strutwork.core.error.StrutworkExceptions;
import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.spi.RemoteTarget;
import dev.strutwork.core.spi.RemoteTransport;
import dev.strutwork.core.spi.ResilienceGuard;
import dev.strutwork.core.spi.ResilienceGuard.CallMode;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** {@code remote}: a service in another STRUTWORK application, over the transport configured for the target. */
public final class RemoteInvoker implements ProtocolInvoker {

    /** A target together with the transport that reaches it. */
    public record Route(RemoteTarget target, RemoteTransport transport) {
    }

    private final Map<String, Route> routes;
    private final ResilienceGuard guard;

    public RemoteInvoker(Map<String, Route> routes, ResilienceGuard guard) {
        this.routes = Map.copyOf(routes);
        this.guard = guard;
    }

    @Override
    public String protocol() {
        return "remote";
    }

    @Override
    public JsonNode invoke(Invocation invocation, ExecutionContext context) {
        Route route = routes.get(invocation.target());
        CallMode mode = invocation.idempotent() ? CallMode.IDEMPOTENT : CallMode.SINGLE_ATTEMPT;
        return guard.call(invocation.target(), mode, context, () -> {
            ServiceResponse<JsonNode> response = route.transport().call(route.target(), invocation.service(), invocation.input(), context);
            Outcome status = response.status();
            if (status == Outcome.UNAUTHENTICATED || status == Outcome.FORBIDDEN) {
                // This application's credential was refused. That is our fault, not the end user's.
                throw new SystemException(Outcome.DOWNSTREAM_ERROR, "DOWNSTREAM_ACCESS_REFUSED",
                        invocation.target() + " refused this application", null);
            }
            if (status == Outcome.RATE_LIMITED) {
                // This application's allowance is used up, not the end user's.
                throw new SystemException(Outcome.OVERLOADED, "DOWNSTREAM_RATE_LIMITED", invocation.target() + " is limiting this application", null);
            }
            if (!status.isSuccess()) {
                throw StrutworkExceptions.fromResponse(response);
            }
            return response.body();
        });
    }

    @Override
    public void verify(Invocation invocation) {
        if (invocation.target() == null || !routes.containsKey(invocation.target())) {
            throw new IllegalStateException("unknown remote target " + invocation.target());
        }
    }
}
