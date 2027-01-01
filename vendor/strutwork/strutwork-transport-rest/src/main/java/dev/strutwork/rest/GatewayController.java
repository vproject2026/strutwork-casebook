package dev.strutwork.rest;

import dev.strutwork.core.engine.ServiceEntryPoint;
import dev.strutwork.core.model.ServiceResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Serves every exposed service at {@code POST /api/v1/services/{serviceId}}. */
@RestController
public class GatewayController extends ServiceController {

    public GatewayController(ServiceEntryPoint endpoint) {
        super(endpoint);
    }

    @PostMapping("/api/v1/services/{serviceId}")
    public ResponseEntity<ServiceResponse<JsonNode>> invoke(@PathVariable("serviceId") String serviceId, HttpServletRequest request)
            throws IOException {
        return serve(serviceId, request);
    }
}
