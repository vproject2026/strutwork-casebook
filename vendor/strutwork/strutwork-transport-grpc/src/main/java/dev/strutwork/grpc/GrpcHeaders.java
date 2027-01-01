package dev.strutwork.grpc;

import dev.strutwork.core.spi.TransportHeaders;
import io.grpc.Metadata;

final class GrpcHeaders {

    static final Metadata.Key<String> API_KEY = Metadata.Key.of(TransportHeaders.API_KEY, Metadata.ASCII_STRING_MARSHALLER);
    static final Metadata.Key<String> TRACE_ID = Metadata.Key.of(TransportHeaders.TRACE_ID, Metadata.ASCII_STRING_MARSHALLER);
    static final Metadata.Key<String> ON_BEHALF_OF = Metadata.Key.of(TransportHeaders.ON_BEHALF_OF, Metadata.ASCII_STRING_MARSHALLER);
    static final Metadata.Key<String> IDEMPOTENCY_KEY = Metadata.Key.of(TransportHeaders.IDEMPOTENCY_KEY, Metadata.ASCII_STRING_MARSHALLER);

    private GrpcHeaders() {
    }
}
