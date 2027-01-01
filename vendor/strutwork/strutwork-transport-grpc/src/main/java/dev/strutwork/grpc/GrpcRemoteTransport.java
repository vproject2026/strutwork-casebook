package dev.strutwork.grpc;

import com.google.protobuf.ByteString;
import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.model.ResponseHead;
import dev.strutwork.core.spi.RemoteTarget;
import dev.strutwork.core.spi.RemoteTransport;
import dev.strutwork.grpc.proto.InvokeRequest;
import dev.strutwork.grpc.proto.InvokeResponse;
import dev.strutwork.grpc.proto.StrutworkGatewayGrpc;
import io.grpc.ChannelCredentials;
import io.grpc.ConnectivityState;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.TlsChannelCredentials;
import io.grpc.stub.MetadataUtils;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Calls another STRUTWORK application over gRPC, reusing one channel per target. */
public final class GrpcRemoteTransport implements RemoteTransport, AutoCloseable {

    private final Map<String, ManagedChannel> channels = new ConcurrentHashMap<>();
    private final JsonMapper mapper;

    public GrpcRemoteTransport(JsonMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public String name() {
        return "grpc";
    }

    @Override
    public ServiceResponse<JsonNode> call(RemoteTarget target, String serviceId, JsonNode body, ExecutionContext context) {
        Metadata headers = new Metadata();
        headers.put(GrpcHeaders.TRACE_ID, context.traceId());
        if (target.credential() != null) {
            headers.put(GrpcHeaders.API_KEY, target.credential());
        }
        if (target.forwardUser() && !context.principal().isAnonymous()) {
            headers.put(GrpcHeaders.ON_BEHALF_OF, context.userId());
        }
        InvokeRequest request = InvokeRequest.newBuilder().setServiceId(serviceId).setRefresh(context.refresh())
                .setJsonBody(ByteString.copyFrom(mapper.writeValueAsBytes(body))).build();
        try {
            InvokeResponse response = StrutworkGatewayGrpc.newBlockingStub(channel(target))
                    .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                    .withDeadlineAfter(Math.max(1, context.remaining().toMillis()), TimeUnit.MILLISECONDS)
                    .invoke(request);
            JsonNode result = response.getJsonBody().isEmpty() ? null : mapper.readTree(response.getJsonBody().toByteArray());
            return new ServiceResponse<>(new ResponseHead(response.getServiceId(), response.getTraceId(), response.getStatus(),
                    response.getCode(), response.getMessage()), result, Map.copyOf(response.getMetaMap()));
        } catch (StatusRuntimeException e) {
            boolean late = e.getStatus().getCode() == Status.Code.DEADLINE_EXCEEDED;
            throw late ? new SystemException(Outcome.TIMEOUT, "TIMEOUT", target.name() + " did not answer in time", e)
                    : new SystemException(Outcome.DOWNSTREAM_ERROR, "DOWNSTREAM_UNREACHABLE", target.name() + " could not be reached", e);
        } catch (JacksonException e) {
            throw new SystemException(Outcome.DOWNSTREAM_ERROR, "DOWNSTREAM_ERROR", target.name() + " sent an unexpected answer", e);
        }
    }

    private ManagedChannel channel(RemoteTarget target) {
        ManagedChannel channel = channels.computeIfAbsent(target.name(), name -> {
            ChannelCredentials credentials = target.plaintext() ? InsecureChannelCredentials.create() : TlsChannelCredentials.create();
            // The pings notice a connection that died without being closed.
            return Grpc.newChannelBuilder(target.address(), credentials)
                    .keepAliveTime(30, TimeUnit.SECONDS).keepAliveTimeout(5, TimeUnit.SECONDS).build();
        });
        if (channel.getState(false) == ConnectivityState.TRANSIENT_FAILURE) {
            // gRPC may otherwise wait up to two minutes. The circuit breaker already limits how often this happens.
            channel.resetConnectBackoff();
        }
        return channel;
    }

    @Override
    public void close() {
        channels.values().forEach(ManagedChannel::shutdown);
    }
}
