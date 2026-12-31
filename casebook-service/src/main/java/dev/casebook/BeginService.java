package dev.casebook;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.service.LogicService;
import dev.strutwork.core.service.ServiceDescriptor;
import org.springframework.stereotype.Component;

/** First step of an investigation: takes its place in line before the sources are asked. */
@Component
class BeginService extends LogicService<BeginService.Request, BeginService.Ticket> {

    record Request(String reference) {
    }

    record Ticket(long number) {
    }

    private final CaseFiles cases;

    BeginService(CaseFiles cases) {
        super(ServiceDescriptor.of("case.begin", Request.class, Ticket.class).build());
        this.cases = cases;
    }

    @Override
    protected Ticket execute(Request request, ExecutionContext context) {
        return new Ticket(cases.takeTicket());
    }
}
