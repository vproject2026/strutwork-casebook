package dev.casebook;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.service.LogicService;
import dev.strutwork.core.service.ServiceDescriptor;
import org.springframework.stereotype.Component;

/** Answers a challenge, which puts the disputed record back in use. */
@Component
class AnswerService extends LogicService<AnswerService.Request, CaseView> {

    record Request(String reference, String recordId, String reason) {
    }

    private final CaseFiles cases;

    AnswerService(CaseFiles cases) {
        super(ServiceDescriptor.of("case.answer", Request.class, CaseView.class).exposed().roles("INVESTIGATOR")
                .schema("schemas/record.json").build());
        this.cases = cases;
    }

    @Override
    protected CaseView execute(Request request, ExecutionContext context) {
        return cases.answer(request.reference(), request.recordId(), request.reason(), context);
    }
}
