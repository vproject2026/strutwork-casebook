package dev.strutwork.orchestration;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.service.StrutService;
import dev.strutwork.core.service.ServiceDescriptor;
import tools.jackson.databind.JsonNode;

/** Family for services whose steps are defined in {@code orchestrations/<name>.xml}. */
public abstract class FlowService<I, O> extends StrutService<I, O> {

    private final OrchestrationEngine engine;

    protected FlowService(ServiceDescriptor<I, O> descriptor, OrchestrationEngine engine) {
        super(descriptor);
        this.engine = engine;
    }

    /** Needs a run journal that remembers keys, and at least one step that can be undone. */
    @Override
    public final boolean acceptsIdempotencyKey() {
        return engine.acceptsIdempotencyKey(descriptor().id());
    }

    /** Converts the mapped result. Override to calculate values that XML mappings cannot express. Also runs for repeated requests. */
    protected O toReply(I request, JsonNode result, ExecutionContext context) {
        return engine.mapper().treeToValue(result, descriptor().responseType());
    }

    @Override
    public final O invoke(I request, ExecutionContext context) {
        JsonNode input = engine.mapper().valueToTree(request);
        return toReply(request, engine.run(descriptor().id(), input, context), context);
    }
}
