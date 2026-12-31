package dev.strutwork.orchestration;

import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.service.IntegrationGateway;
import dev.strutwork.core.spi.AdapterRequest;
import dev.strutwork.core.spi.AdapterResponse;
import tools.jackson.databind.JsonNode;

/** {@code external}: POSTs to an integration adapter. Use an integration service when more control is needed. */
public final class ExternalInvoker implements ProtocolInvoker {

    private final IntegrationGateway gateway;

    public ExternalInvoker(IntegrationGateway gateway) {
        this.gateway = gateway;
    }

    @Override
    public String protocol() {
        return "external";
    }

    @Override
    public JsonNode invoke(Invocation invocation, ExecutionContext context) {
        String key = invocation.idempotent() ? invocation.key() : null;
        AdapterResponse response = gateway.call(invocation.target(),
                AdapterRequest.post(invocation.service(), invocation.input(), key), context);
        if (!response.isSuccess()) {
            throw new BusinessException("EXTERNAL_REFUSED", invocation.target() + " refused the request");
        }
        return response.body();
    }

    @Override
    public void verify(Invocation invocation) {
        gateway.require(String.valueOf(invocation.target()));
        if (invocation.idempotent() && invocation.key() == null) {
            throw new IllegalStateException("idempotent external calls need a key");
        }
    }
}
