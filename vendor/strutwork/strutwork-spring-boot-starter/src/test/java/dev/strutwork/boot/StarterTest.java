package dev.strutwork.boot;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.Sensitive;
import dev.strutwork.core.service.LogicService;
import dev.strutwork.core.service.ServiceDescriptor;
import dev.strutwork.orchestration.FlowService;
import dev.strutwork.orchestration.OrchestrationEngine;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Starts a real application that calls itself over REST and gRPC. */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT,
        properties = {"logging.level.dev.strutwork=DEBUG", "logging.structured.format.console=ecs"})
class StarterTest {

    // SHA-256 of "test-key"
    private static final String HASH = "62af8704764faf8ea82fc61ce9c4c3908b6cb97d463a634e9e587d7c885db0ef";
    private static final int REST = freePort();
    private static final int GRPC = freePort();

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class App {

        @Bean
        LogicService<JsonNode, JsonNode> echo() {
            return new LogicService<>(ServiceDescriptor.of("t.echo", JsonNode.class, JsonNode.class).exposed().build()) {
                @Override
                protected JsonNode execute(JsonNode request, ExecutionContext context) {
                    return JsonMapper.shared().createObjectNode().put("via", context.channel()).put("trace", context.traceId())
                            .put("user", context.userId());
                }
            };
        }

        record Contact(String name, @Sensitive String nickname, String user) {
        }

        @Bean
        LogicService<JsonNode, Contact> contact() {
            return new LogicService<>(ServiceDescriptor.of("t.contact", JsonNode.class, Contact.class).exposed().roles("READ")
                    .schema("schemas/contact.json").readOnly().tool("Returns a contact by id").build()) {
                @Override
                protected Contact execute(JsonNode request, ExecutionContext context) {
                    return new Contact("Ann", "Annie", context.userId());
                }
            };
        }

        @Bean
        LogicService<JsonNode, JsonNode> secret() {
            return new LogicService<>(ServiceDescriptor.of("t.secret", JsonNode.class, JsonNode.class).exposed().roles("ADMIN")
                    .schema("schemas/contact.json").readOnly().tool("Only for administrators").build()) {
                @Override
                protected JsonNode execute(JsonNode request, ExecutionContext context) {
                    return request;
                }
            };
        }

        @Bean
        FlowService<JsonNode, JsonNode> both(OrchestrationEngine engine) {
            return new FlowService<>(ServiceDescriptor.of("t.both", JsonNode.class, JsonNode.class).exposed().build(), engine) {
            };
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        // With a name, structured logs contain their own "service" object.
        registry.add("spring.application.name", () -> "starter-test");
        registry.add("server.port", () -> REST);
        registry.add("strutwork.grpc.enabled", () -> true);
        registry.add("strutwork.grpc.port", () -> GRPC);
        registry.add("strutwork.security.api-keys[0].principal", () -> "tester");
        registry.add("strutwork.security.api-keys[0].sha256", () -> HASH);
        registry.add("strutwork.security.api-keys[0].may-act-for-users", () -> true);
        registry.add("strutwork.security.api-keys[1].principal", () -> "agent");
        registry.add("strutwork.security.api-keys[1].roles", () -> "READ");
        registry.add("strutwork.security.api-keys[1].sha256", () -> "112a8d31e2b0fb3f207031fef32f7a7245f787b4d4e85b45f65aa5b83435368c");
        registry.add("strutwork.security.api-keys[2].principal", () -> "eager");
        registry.add("strutwork.security.api-keys[2].requests-per-minute", () -> 2);
        registry.add("strutwork.security.api-keys[2].sha256", () -> "83707ba80e372c60c0ba7651c269bdd3241b260556a8913e0209220dac9b26da");
        registry.add("strutwork.security.api-keys[3].principal", () -> "switched-off");
        registry.add("strutwork.security.api-keys[3].sha256", () -> "");
        registry.add("strutwork.mcp.enabled", () -> true);
        registry.add("strutwork.remotes.self-rest.forward-user", () -> true);
        registry.add("strutwork.remotes.self-grpc.forward-user", () -> true);
        registry.add("strutwork.remotes.self-rest.address", () -> "http://127.0.0.1:" + REST);
        registry.add("strutwork.remotes.self-rest.credential", () -> "test-key");
        registry.add("strutwork.remotes.self-grpc.transport", () -> "grpc");
        registry.add("strutwork.remotes.self-grpc.address", () -> "127.0.0.1:" + GRPC);
        registry.add("strutwork.remotes.self-grpc.credential", () -> "test-key");
        registry.add("strutwork.remotes.self-grpc.plaintext", () -> true);
    }

    @Test
    void oneTraceSpansBothTransportsAndLogsAreMasked(CapturedOutput output) throws Exception {
        HttpResponse<String> response = post("t.both", "{\"card\":\"4111111111111111\",\"password\":\"hunter2\"}", "test-key");
        JsonNode body = JsonMapper.shared().readTree(response.body()).get("body");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(body.get("rest").get("via").stringValue()).isEqualTo("rest");
        assertThat(body.get("grpc").get("via").stringValue()).isEqualTo("grpc");
        assertThat(body.get("rest").get("trace")).isEqualTo(body.get("grpc").get("trace"));
        assertThat(body.get("rest").get("trace").stringValue()).isEqualTo("trace-from-test");
        assertThat(output).contains("service.completed", "service.request", "****1111").doesNotContain("failed to append", "4111111111111111", "hunter2", "test-key");
    }

    @Test
    void theEndUserIsForwardedOverBothTransports() throws Exception {
        HttpResponse<String> response = post("t.both", "{}", "test-key", "x-strutwork-user", "bob");
        JsonNode body = JsonMapper.shared().readTree(response.body()).get("body");
        assertThat(body.get("rest").get("user").stringValue()).isEqualTo("bob");
        assertThat(body.get("grpc").get("user").stringValue()).isEqualTo("bob");
        assertThat(post("t.echo", "{}", "agent-key", "x-strutwork-user", "bob").statusCode()).isEqualTo(403);
    }

    @Test
    void aCallerThatUsedUpItsAllowanceIsToldToWait() throws Exception {
        assertThat(post("t.echo", "{}", "eager-key").statusCode()).isEqualTo(200);
        assertThat(post("t.echo", "{}", "eager-key").statusCode()).isEqualTo(200);
        HttpResponse<String> refused = post("t.echo", "{}", "eager-key");
        assertThat(refused.statusCode()).isEqualTo(429);
        assertThat(refused.headers().firstValue("Retry-After")).isPresent();
        assertThat(post("t.echo", "{}", "test-key").statusCode()).isEqualTo(200);
    }

    @Test
    void agentsSeeAndUseOnlyTheirReadOnlyTools() {
        try (McpSyncClient client = mcp("agent-key", null)) {
            client.initialize();
            assertThat(client.listTools().tools()).singleElement().satisfies(tool -> {
                assertThat(tool.name()).isEqualTo("t_contact");
                assertThat(tool.annotations().readOnlyHint()).isTrue();
                assertThat(tool.inputSchema()).containsKey("properties");
            });
            CallToolResult found = client.callTool(CallToolRequest.builder("t_contact").arguments(Map.of("id", "7")).build());
            assertThat(found.isError()).isFalse();
            assertThat(found.structuredContent().toString()).contains("Ann", "agent").doesNotContain("Annie");
            assertThat(found.content().toString()).doesNotContain("Annie");

            CallToolResult invalid = client.callTool(CallToolRequest.builder("t_contact").arguments(Map.of("other", "hunter2")).build());
            assertThat(invalid.isError()).isTrue();
            assertThat(invalid.content().toString()).contains("INVALID_REQUEST").doesNotContain("hunter2");
            // Hidden from the list, but a model can still guess the name.
            CallToolResult hidden = client.callTool(CallToolRequest.builder("t_secret").arguments(Map.of("id", "7")).build());
            assertThat(hidden.isError()).isTrue();
            assertThat(hidden.content().toString()).contains("FORBIDDEN");
            assertThatThrownBy(() -> client.callTool(CallToolRequest.builder("t_echo").build())).hasMessageContaining("Unknown tool");
        }
        try (McpSyncClient client = mcp("agent-key", "bob")) {
            client.initialize();
            CallToolResult refused = client.callTool(CallToolRequest.builder("t_contact").arguments(Map.of("id", "7")).build());
            assertThat(refused.content().toString()).contains("MAY_NOT_ACT_FOR_USERS");
        }
    }

    @Test
    void theToolEndpointNeedsACredentialAndRefusesWebPages() throws Exception {
        String list = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
        HttpResponse<String> refused = send("/mcp", list, null, "Accept", "application/json, text/event-stream");
        assertThat(refused.statusCode()).isEqualTo(401);
        assertThat(refused.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        assertThat(send("/mcp", list, "", "Accept", "application/json, text/event-stream").statusCode()).isEqualTo(401);
        assertThat(send("/mcp", list, "agent-key", "Accept", "application/json, text/event-stream",
                "Origin", "https://evil.example").statusCode()).isEqualTo(403);
        assertThat(send("/mcp", list, "agent-key", "Accept", "application/json, text/event-stream").body()).contains("t_contact");
    }

    private static McpSyncClient mcp(String key, String user) {
        HttpRequest.Builder request = HttpRequest.newBuilder().header("Authorization", "Bearer " + key);
        if (user != null) {
            request.header("x-strutwork-user", user);
        }
        var transport = HttpClientStreamableHttpTransport.builder("http://127.0.0.1:" + REST).endpoint("/mcp").requestBuilder(request).build();
        return McpClient.sync(transport).build();
    }

    @Test
    void refusesWithoutCredentialAndMarkup() throws Exception {
        assertThat(post("t.echo", "{}", null).statusCode()).isEqualTo(401);
        assertThat(post("t.echo", "{\"a\":\"<script>1</script>\"}", "test-key").statusCode()).isEqualTo(400);
        assertThat(post("t.unknown", "{}", "test-key").statusCode()).isEqualTo(404);
    }

    private static HttpResponse<String> post(String service, String body, String key, String... headers) throws Exception {
        return send("/api/v1/services/" + service, body, key, headers);
    }

    private static HttpResponse<String> send(String path, String body, String key, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + REST + path))
                .header("Content-Type", "application/json")
                .header("x-trace-id", "trace-from-test").POST(HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) {
            request.headers(headers);
        }
        if (key != null) {
            request.header("x-api-key", key);
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
