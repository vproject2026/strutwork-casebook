package dev.casebook.shop;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.service.LogicService;
import dev.strutwork.core.service.ServiceDescriptor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("demo")
class OutageService extends LogicService<OutageService.Request, OutageService.Request> {

    record Request(String source, boolean down) {
    }

    private final Outages outages;

    OutageService(Outages outages) {
        super(ServiceDescriptor.of("demo.outage", Request.class, Request.class).exposed().roles("DEMO")
                .schema("schemas/outage.json").build());
        this.outages = outages;
    }

    @Override
    protected Request execute(Request request, ExecutionContext context) {
        outages.set(request.source(), request.down());
        return request;
    }
}
