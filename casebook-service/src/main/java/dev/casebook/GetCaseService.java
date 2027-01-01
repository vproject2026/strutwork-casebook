package dev.casebook;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.service.LogicService;
import dev.strutwork.core.service.ServiceDescriptor;
import org.springframework.stereotype.Component;

/** Returns a case as it stands, without asking the source systems. Also offered to agents as an MCP tool. */
@Component
class GetCaseService extends LogicService<GetCaseService.Query, CaseView> {

    record Query(String reference) {
    }

    private final CaseFiles cases;

    GetCaseService(CaseFiles cases) {
        super(ServiceDescriptor.of("case.get", Query.class, CaseView.class).exposed().roles("INVESTIGATOR", "CASE_READ")
                .schema("schemas/reference.json").readOnly()
                .tool("Returns the case file of one reference, such as an order number: the verdict, the advice, and every record with its evidence. Needs the reference.")
                .build());
        this.cases = cases;
    }

    @Override
    protected CaseView execute(Query query, ExecutionContext context) {
        return cases.view(query.reference(), context);
    }
}
