package dev.strutwork.core.spi;

import dev.strutwork.core.model.ExecutionContext;

/** Speaks one external system's protocol. Implement it to add SOAP, FTP or a vendor SDK. */
public interface IntegrationAdapter {

    String id();

    AdapterResponse exchange(AdapterRequest request, ExecutionContext context) throws Exception;
}
