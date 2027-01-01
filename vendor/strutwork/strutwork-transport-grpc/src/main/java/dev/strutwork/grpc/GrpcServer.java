package dev.strutwork.grpc;

import com.google.protobuf.ByteString;
import dev.strutwork.core.engine.ServiceEntryPoint;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.model.RawRequest;
import dev.strutwork.grpc.proto.InvokeRequest;
import dev.strutwork.grpc.proto.InvokeResponse;
import dev.strutwork.grpc.proto.StrutworkGatewayGrpc;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.Deadline;
import io.grpc.Grpc;
import io.grpc.InsecureServerCredentials;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerCredentials;
import io.grpc.ServerInterceptor;
import io.grpc.TlsServerCredentials;
import io.grpc.stub.StreamObserver;
import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** gRPC entry point. Service failures are carried in the response envelope, not as gRPC status codes. */
public final class GrpcServer implements AutoCloseable {

    private static final Context.Key<Metadata> HEADERS = Context.key("strutwork-headers");

    /** @param certificate PEM chain, or null to serve plaintext behind a mesh or on a trusted network */
    public record Settings(int port, File certificate, File privateKey) {
    }

    private final Server server;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public GrpcServer(Settings settings, ServiceEntryPoint endpoint, JsonMapper mapper) {
        try {
            ServerCredentials credentials = settings.certificate() == null ? InsecureServerCredentials.create()
                    : TlsServerCredentials.create(settings.certificate(), settings.privateKey());
            this.server = Grpc.newServerBuilderForPort(settings.port(), credentials).permitKeepAliveTime(20, TimeUnit.SECONDS)
                    .executor(executor)
                    .maxInboundMessageSize(endpoint.maxBodyBytes() + 1024)
                    .intercept(new HeaderInterceptor())
                    .addService(new Gateway(endpoint, mapper))
                    .build();
        } catch (IOException e) {
            throw new IllegalStateException("gRPC server certificate could not be read", e);
        }
    }

    public void start() {
        try {
            server.start();
        } catch (IOException e) {
            throw new IllegalStateException("gRPC server could not start", e);
        }
    }

    public int port() {
        return server.getPort();
    }

    @Override
    public void close() {
        server.shutdown();
        try {
            if (!server.awaitTermination(10, TimeUnit.SECONDS)) {
                server.shutdownNow();
            }
        } catch (InterruptedException e) {
            server.shutdownNow();
            Thread.currentThread().interrupt();
        }
        executor.shutdown();
    }

    private static final class HeaderInterceptor implements ServerInterceptor {
        @Override
        public <I, O> ServerCall.Listener<I> interceptCall(ServerCall<I, O> call, Metadata headers, ServerCallHandler<I, O> next) {
            return Contexts.interceptCall(Context.current().withValue(HEADERS, headers), call, headers, next);
        }
    }

    private static final class Gateway extends StrutworkGatewayGrpc.StrutworkGatewayImplBase {
        private final ServiceEntryPoint endpoint;
        private final JsonMapper mapper;

        private Gateway(ServiceEntryPoint endpoint, JsonMapper mapper) {
            this.endpoint = endpoint;
            this.mapper = mapper;
        }

        @Override
        public void invoke(InvokeRequest request, StreamObserver<InvokeResponse> observer) {
            Metadata headers = HEADERS.get();
            Deadline deadline = Context.current().getDeadline();
            Duration budget = deadline == null ? null : Duration.ofMillis(Math.max(0, deadline.timeRemaining(TimeUnit.MILLISECONDS)));
            ServiceResponse<JsonNode> result = endpoint.handle(new RawRequest(request.getServiceId(), "grpc",
                    request.getJsonBody().toByteArray(), headers.get(GrpcHeaders.TRACE_ID), headers.get(GrpcHeaders.API_KEY),
                    null, request.getRefresh(), budget, headers.get(GrpcHeaders.ON_BEHALF_OF), headers.get(GrpcHeaders.IDEMPOTENCY_KEY)));
            InvokeResponse.Builder response = InvokeResponse.newBuilder()
                    .setServiceId(result.head().serviceId()).setTraceId(result.head().traceId())
                    .setStatus(result.head().status()).setCode(result.head().code()).setMessage(result.head().message());
            result.meta().forEach((key, value) -> response.putMeta(key, String.valueOf(value)));
            if (result.body() != null) {
                response.setJsonBody(ByteString.copyFrom(mapper.writeValueAsBytes(result.body())));
            }
            observer.onNext(response.build());
            observer.onCompleted();
        }
    }
}
