package dev.casebook;

import com.sun.net.httpserver.HttpServer;
import dev.casebook.CasebookSettings.RuleSettings;
import dev.casebook.CasebookSettings.SystemSettings;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.Principal;
import dev.strutwork.core.spi.ResilienceGuard;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

/** Real HTTP calls: what counts as an answer, as "no record" and as silence. */
class SourceSystemsTest {

    private static final RuleSettings RULE = new RuleSettings("ANY", List.of("a"), "!a.found", "", "");

    private HttpServer server;
    private String url;
    private int status = 200;
    private String answer = "{}";
    private String asked;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            asked = exchange.getRequestMethod() + " " + exchange.getRequestURI() + " " + exchange.getRequestHeaders().getFirst("Authorization") + " "
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/api";
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void readsOnlyTheConfiguredFields() {
        answer = "{\"state\":\"OPEN\",\"card\":\"4111\",\"price\":{\"total\":12.50}}";
        assertThat(ask(system(null, null, Map.of("status", "/state", "total", "/price/total", "note", "/note?"))))
                .isEqualTo("{\"found\":true,\"note\":null,\"status\":\"OPEN\",\"total\":12.50}");
        assertThat(asked).isEqualTo("GET /api/things/X-1?by=X-1 Bearer key ");
    }

    @Test
    void aBodyIsSentWithTheReference() {
        answer = "{\"state\":\"OPEN\"}";
        ask(new SystemSettings("a", url, "POST", "/find", Map.of(), Map.of(), "{\"id\":\"{reference}\"}", null, null, Map.of("status", "/state")));
        assertThat(asked).startsWith("POST /api/find").endsWith("{\"id\":\"X-1\"}");
    }

    @Test
    void a404MeansNoRecord() {
        status = 404;
        answer = "{\"error\":\"THING_NOT_FOUND\"}";
        assertThat(ask(system(null, null, Map.of("status", "/state")))).isEqualTo("{\"found\":false}");
        assertThat(ask(system(null, "THING_NOT_FOUND", Map.of("status", "/state")))).isEqualTo("{\"found\":false}");
    }

    @Test
    void a404FromAWrongAddressIsSilence() {
        status = 404;
        answer = "{\"error\":\"Not Found\",\"path\":\"/api/things\"}";
        assertThat(ask(system(null, "THING_NOT_FOUND", Map.of("status", "/state")))).isNull();
        assertThat(ask(system("/0", null, Map.of("status", "/0/state")))).isNull();
    }

    @Test
    void anEmptyListOrAFalseFlagMeansNoRecord() {
        answer = "[]";
        assertThat(ask(system("/0", null, Map.of("status", "/0/state")))).isEqualTo("{\"found\":false}");
        answer = "{\"items\":[]}";
        assertThat(ask(system("/items/0", null, Map.of("status", "/items/0/state")))).isEqualTo("{\"found\":false}");
        answer = "{\"found\":false}";
        assertThat(ask(system("/found", null, Map.of("status", "/state")))).isEqualTo("{\"found\":false}");
    }

    @Test
    void anythingUnexpectedIsSilence() {
        Map<String, String> fields = Map.of("status", "/state");
        answer = "{\"renamed\":\"OPEN\"}";
        assertThat(ask(system(null, null, fields))).as("missing field").isNull();
        assertThat(ask(system("/found", null, fields))).as("missing flag").isNull();
        answer = "{\"state\":{\"code\":\"OPEN\"}}";
        assertThat(ask(system(null, null, fields))).as("not a single value").isNull();
        answer = "<html>";
        assertThat(ask(system(null, null, fields))).as("not JSON").isNull();
        for (int refused : new int[] {302, 400, 401, 403, 429, 500}) {
            status = refused;
            answer = "{\"state\":\"OPEN\"}";
            assertThat(ask(system(null, null, fields))).as("status " + refused).isNull();
        }
        stop();
        assertThat(ask(system(null, null, fields))).as("down").isNull();
    }

    private SystemSettings system(String found, String notFoundText, Map<String, String> fields) {
        return new SystemSettings("a", url, "GET", "/things/{reference}", Map.of("by", "{reference}"), Map.of("Authorization", "Bearer key"), null, found, notFoundText, fields);
    }

    /** Facts of the system as sorted JSON text, or null when it gave no usable answer. */
    private String ask(SystemSettings system) {
        SystemSettings down = new SystemSettings("b", "http://127.0.0.1:1", "GET", "/{reference}", Map.of(), Map.of(), null, null, null, Map.of("x", "/x"));
        SourceSystems systems = new SourceSystems(new CasebookSettings(List.of(down, system), List.of(RULE)), ResilienceGuard.none());
        Map<String, JsonNode> answers = systems.ask("X-1", ExecutionContext.of("trace-0001", new Principal("test", Set.of()), "test", Duration.ofSeconds(5)));
        assertThat(answers).doesNotContainKey("b");
        JsonNode facts = answers.get("a");
        if (facts == null) {
            return null;
        }
        return facts.properties().stream().sorted(Map.Entry.comparingByKey()).map(field -> "\"" + field.getKey() + "\":" + field.getValue())
                .collect(Collectors.joining(",", "{", "}"));
    }
}
