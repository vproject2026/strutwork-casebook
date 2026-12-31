package dev.strutwork.core.spi;

import tools.jackson.databind.JsonNode;

/** Answer from an external system. Status is always below 500; anything higher is thrown as a system failure. */
public record AdapterResponse(int status, JsonNode body) {

    public boolean isSuccess() {
        return status >= 200 && status < 300;
    }
}
