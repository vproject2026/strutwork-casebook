package dev.casebook;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.service.LogicService;
import dev.strutwork.core.service.ServiceDescriptor;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** Last step of an investigation: turns the answers into records and a decision. An answer is null when its system was unreachable. */
@Component
class UpdateService extends LogicService<UpdateService.Request, CaseView> {

    record Request(String reference, long ticket, JsonNode order, JsonNode payment, JsonNode stock) {
    }

    private final CaseFiles cases;

    UpdateService(CaseFiles cases) {
        super(ServiceDescriptor.of("case.update", Request.class, CaseView.class).build());
        this.cases = cases;
    }

    @Override
    protected CaseView execute(Request request, ExecutionContext context) {
        Map<Source, JsonNode> answers = new EnumMap<>(Source.class);
        add(answers, Source.ORDER, request.order());
        add(answers, Source.PAYMENT, request.payment());
        add(answers, Source.STOCK, request.stock());
        return cases.update(request.reference(), request.ticket(), answers, context);
    }

    private static void add(Map<Source, JsonNode> answers, Source source, JsonNode answer) {
        if (answer != null && answer.isObject()) {
            answers.put(source, answer);
        }
    }
}
