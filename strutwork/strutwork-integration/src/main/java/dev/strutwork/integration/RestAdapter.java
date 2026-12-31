package dev.strutwork.integration;

import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.spi.AdapterRequest;
import dev.strutwork.core.spi.AdapterResponse;
import dev.strutwork.core.spi.IntegrationAdapter;
import dev.strutwork.core.spi.TransportHeaders;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.stream.Collectors;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** JSON over HTTP to one configured base address. Redirects are not followed. */
public final class RestAdapter implements IntegrationAdapter {

    private static final int MAX_RESPONSE_BYTES = 5 * 1024 * 1024;

    private final String id;
    private final String baseUrl;
    private final Map<String, String> headers;
    private final HttpClient client;
    private final JsonMapper mapper;

    public RestAdapter(String id, String baseUrl, Map<String, String> headers, HttpClient client, JsonMapper mapper) {
        this.id = id;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.headers = Map.copyOf(headers);
        this.client = client;
        this.mapper = mapper;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public AdapterResponse exchange(AdapterRequest request, ExecutionContext context) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(request))
                .timeout(context.remaining().plusMillis(1))
                .header("Accept", "application/json")
                .header(TransportHeaders.TRACE_ID, context.traceId());
        headers.forEach(builder::setHeader);
        request.headers().forEach(builder::setHeader);
        if (request.body() == null) {
            builder.method(request.method(), HttpRequest.BodyPublishers.noBody());
        } else {
            builder.setHeader("Content-Type", "application/json")
                    .method(request.method(), HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(request.body())));
        }
        return exchange(builder.build());
    }

    private AdapterResponse exchange(HttpRequest request) throws Exception {
        try {
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = response.body()) {
                int status = response.statusCode();
                if (status >= 500 || status == 429) {
                    throw failure("DOWNSTREAM_ERROR", id + " answered with status " + status, null);
                }
                byte[] bytes = in.readNBytes(MAX_RESPONSE_BYTES + 1);
                if (bytes.length > MAX_RESPONSE_BYTES) {
                    throw failure("DOWNSTREAM_ERROR", id + " sent an oversized answer", null);
                }
                JsonNode body = bytes.length == 0 ? mapper.nullNode() : mapper.readTree(bytes);
                return new AdapterResponse(status, body);
            }
        } catch (HttpTimeoutException e) {
            throw new SystemException(Outcome.TIMEOUT, "TIMEOUT", id + " did not answer in time", e);
        } catch (java.io.IOException e) {
            throw failure("DOWNSTREAM_UNREACHABLE", id + " could not be reached", e);
        } catch (JacksonException e) {
            throw failure("DOWNSTREAM_ERROR", id + " did not answer with JSON", e);
        }
    }

    private URI uri(AdapterRequest request) {
        String path = request.path();
        if (!path.startsWith("/") || path.contains("..") || path.contains("?") || path.contains("#")) {
            throw new IllegalArgumentException("Adapter path must be absolute and must not contain '..', '?' or '#'");
        }
        String query = request.query().entrySet().stream()
                .map(e -> encode(e.getKey()) + "=" + encode(e.getValue())).sorted().collect(Collectors.joining("&"));
        return URI.create(baseUrl + path + (query.isEmpty() ? "" : "?" + query));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static SystemException failure(String code, String message, Throwable cause) {
        return new SystemException(Outcome.DOWNSTREAM_ERROR, code, message, cause);
    }
}
