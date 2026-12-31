package dev.casebook;

import dev.strutwork.core.service.ServiceDescriptor;
import dev.strutwork.orchestration.FlowService;
import dev.strutwork.orchestration.OrchestrationEngine;
import org.springframework.stereotype.Component;

/** Asks the three systems at once and updates the case. The steps are in {@code orchestrations/case-investigate.xml}. */
@Component
class InvestigateService extends FlowService<InvestigateService.Request, CaseView> {

    record Request(String reference) {
    }

    InvestigateService(OrchestrationEngine engine) {
        super(ServiceDescriptor.of("case.investigate", Request.class, CaseView.class).exposed().roles("INVESTIGATOR")
                .schema("schemas/reference.json").build(), engine);
    }
}
