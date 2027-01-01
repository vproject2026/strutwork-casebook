package dev.strutwork.integration;

import com.sun.net.httpserver.HttpServer;
import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.model.Principal;
import dev.strutwork.core.spi.AdapterRequest;
import dev.strutwork.core.spi.AdapterResponse;
import dev.strutwork.core.spi.RemoteTarget;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IntegrationTest {

    private final JsonMapper mapper = JsonMapper.shared();
    private final ExecutionContext context = ExecutionContext.of("trace-0001", Principal.ANONYMOUS, "test", Duration.ofSeconds(5));
    private final AtomicReference<String> seen = new AtomicReference<>();
    private HttpServer server;
    private String address;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        reply("/ok", 200, "{\"a\":1}");
        reply("/refused", 422, "{\"why\":\"limit\"}");
        reply("/down", 503, "oops");
        reply("/html", 200, "<html>");
        reply("/api/v1/services/a.b", 409, "{\"head\":{\"serviceId\":\"a.b\",\"traceId\":\"t\",\"status\":49,\"code\":\"NO\",\"message\":\"no\"},\"body\":null,\"meta\":{}}");
        server.start();
        address = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void restAdapterSeparatesRefusalsFromFailures() throws Exception {
        RestAdapter adapter = new RestAdapter("ext", address, Map.of("X-Key", "k"), HttpClient.newHttpClient(), mapper);
        AdapterResponse ok = adapter.exchange(new AdapterRequest("GET", "/ok", Map.of("q", "a b&c"), null, null), context);
        assertThat(ok.body().get("a").intValue()).isEqualTo(1);
        assertThat(seen.get()).isEqualTo("q=a+b%26c|k|trace-0001");
        assertThat(adapter.exchange(AdapterRequest.get("/refused"), context).status()).isEqualTo(422);
        assertThatThrownBy(() -> adapter.exchange(AdapterRequest.get("/down"), context)).isInstanceOf(SystemException.class);
        assertThatThrownBy(() -> adapter.exchange(AdapterRequest.get("/html"), context)).isInstanceOf(SystemException.class);
        assertThatThrownBy(() -> adapter.exchange(AdapterRequest.get("/../admin"), context)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void remoteTransportReturnsTheOtherServicesEnvelope() {
        RestRemoteTransport transport = new RestRemoteTransport(HttpClient.newHttpClient(), mapper);
        ServiceResponse<JsonNode> response = transport.call(new RemoteTarget("r", address, "k", true), "a.b", mapper.createObjectNode(), context);
        assertThat(response.head().code()).isEqualTo("NO");
        assertThatThrownBy(() -> transport.call(new RemoteTarget("r", address, "k", true), "missing", mapper.createObjectNode(), context))
                .isInstanceOf(SystemException.class);
    }

    @Test
    void stubUsesTheFirstMatchingRule() throws Exception {
        StubAdapter stub = new StubAdapter("s", List.of(
                new StubAdapter.Rule("POST", "/pay", Map.of("/amount", mapper.readTree("13")), 402, null, 0),
                new StubAdapter.Rule("POST", "/pay", null, 200, mapper.readTree("{}"), 0)));
        assertThat(stub.exchange(AdapterRequest.post("/pay", mapper.readTree("{\"amount\":13}"), null), context).status()).isEqualTo(402);
        assertThat(stub.exchange(AdapterRequest.post("/pay", mapper.readTree("{\"amount\":14}"), null), context).status()).isEqualTo(200);
    }

    private void reply(String path, int status, String body) {
        server.createContext(path, exchange -> {
            seen.set(exchange.getRequestURI().getRawQuery() + "|" + exchange.getRequestHeaders().getFirst("X-Key")
                    + "|" + exchange.getRequestHeaders().getFirst("x-trace-id"));
            byte[] bytes = body.getBytes();
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }
}
