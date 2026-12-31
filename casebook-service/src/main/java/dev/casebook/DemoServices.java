package dev.casebook;

import dev.strutwork.core.service.ServiceDescriptor;
import dev.strutwork.orchestration.FlowService;
import dev.strutwork.orchestration.OrchestrationEngine;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Pass the demo page's buttons on to the demo shop. They exist only in the demo profile. */
final class DemoServices {

    private DemoServices() {
    }

    @Component
    @Profile("demo")
    static class Change extends FlowService<Change.Request, Change.Request> {

        record Request(String reference, String action) {
        }

        Change(OrchestrationEngine engine) {
            super(ServiceDescriptor.of("demo.change", Request.class, Request.class).exposed().roles("DEMO").schema("schemas/change.json").build(), engine);
        }
    }

    @Component
    @Profile("demo")
    static class Outage extends FlowService<Outage.Request, Outage.Request> {

        record Request(String source, boolean down) {
        }

        Outage(OrchestrationEngine engine) {
            super(ServiceDescriptor.of("demo.outage", Request.class, Request.class).exposed().roles("DEMO").schema("schemas/outage.json").build(), engine);
        }
    }
}
