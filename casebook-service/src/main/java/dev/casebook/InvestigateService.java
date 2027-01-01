package dev.casebook;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.service.LogicService;
import dev.strutwork.core.service.ServiceDescriptor;
import org.springframework.stereotype.Component;

/** Asks the configured systems and updates the case. */
@Component
class InvestigateService extends LogicService<InvestigateService.Request, CaseView> {

    record Request(String reference) {
    }

    private final SourceSystems systems;
    private final CaseFiles cases;

    InvestigateService(SourceSystems systems, CaseFiles cases) {
        super(ServiceDescriptor.of("case.investigate", Request.class, CaseView.class).exposed().roles("INVESTIGATOR")
                .schema("schemas/reference.json").build());
        this.systems = systems;
        this.cases = cases;
    }

    @Override
    protected CaseView execute(Request request, ExecutionContext context) {
        long ticket = cases.takeTicket();
        return cases.update(request.reference(), ticket, systems.ask(request.reference(), context), context);
    }
}
