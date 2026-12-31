package dev.casebook;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.service.LogicService;
import dev.strutwork.core.service.ServiceDescriptor;
import org.springframework.stereotype.Component;

/** Disputes one record of a case. */
@Component
class ChallengeService extends LogicService<ChallengeService.Request, CaseView> {

    record Request(String reference, String recordId, String reason) {
    }

    private final CaseFiles cases;

    ChallengeService(CaseFiles cases) {
        super(ServiceDescriptor.of("case.challenge", Request.class, CaseView.class).exposed().roles("INVESTIGATOR")
                .schema("schemas/record.json").build());
        this.cases = cases;
    }

    @Override
    protected CaseView execute(Request request, ExecutionContext context) {
        return cases.challenge(request.reference(), request.recordId(), request.reason(), context);
    }
}
