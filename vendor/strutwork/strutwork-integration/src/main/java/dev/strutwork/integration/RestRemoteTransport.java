package dev.strutwork.integration;

import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.spi.RemoteTarget;
import dev.strutwork.core.spi.RemoteTransport;
import dev.strutwork.core.spi.TransportHeaders;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Calls another STRUTWORK application through its REST entry point. */
public final class RestRemoteTransport implements RemoteTransport {

    private static final TypeReference<ServiceResponse<JsonNode>> ENVELOPE = new TypeReference<>() {
    };

    private final HttpClient client;
    private final JsonMapper mapper;

    public RestRemoteTransport(HttpClient client, JsonMapper mapper) {
        this.client = client;
        this.mapper = mapper;
    }

    @Override
    public String name() {
        return "rest";
    }

    @Override
    public ServiceResponse<JsonNode> call(RemoteTarget target, String serviceId, JsonNode body, ExecutionContext context) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(target.address() + "/api/v1/services/" + serviceId))
                .timeout(context.remaining().plusMillis(1))
                .header("Content-Type", "application/json")
                .header(TransportHeaders.TRACE_ID, context.traceId())
                .header(TransportHeaders.BUDGET_MS, String.valueOf(context.remaining().toMillis()))
                .header(TransportHeaders.REFRESH, context.refresh() ? "1" : "0")
                .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)));
        if (target.credential() != null) {
            request.header(TransportHeaders.API_KEY, target.credential());
        }
        if (target.forwardUser() && !context.principal().isAnonymous()) {
            request.header(TransportHeaders.ON_BEHALF_OF, context.userId());
        }
        try {
            HttpResponse<byte[]> response = client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
            ServiceResponse<JsonNode> envelope = mapper.readValue(response.body(), ENVELOPE);
            if (envelope == null || envelope.head() == null) {
                throw unreadable(target, response.statusCode(), null);
            }
            return envelope;
        } catch (HttpTimeoutException e) {
            throw new SystemException(Outcome.TIMEOUT, "TIMEOUT", target.name() + " did not answer in time", e);
        } catch (IOException e) {
            throw new SystemException(Outcome.DOWNSTREAM_ERROR, "DOWNSTREAM_UNREACHABLE", target.name() + " could not be reached", e);
        } catch (JacksonException e) {
            throw unreadable(target, 0, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SystemException(Outcome.TIMEOUT, "INTERRUPTED", "The call to " + target.name() + " was interrupted", e);
        }
    }

    private static SystemException unreadable(RemoteTarget target, int status, Exception cause) {
        return new SystemException(Outcome.DOWNSTREAM_ERROR, "DOWNSTREAM_ERROR",
                target.name() + " sent an unexpected answer" + (status == 0 ? "" : " (status " + status + ")"), cause);
    }
}
