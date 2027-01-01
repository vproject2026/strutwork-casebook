package dev.casebook;

import dev.casebook.CasebookSettings.RuleSettings;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.service.LogicService;
import dev.strutwork.core.service.ServiceDescriptor;
import java.util.List;
import org.springframework.stereotype.Component;

/** Says which systems this Casebook asks and which mismatches it looks for. */
@Component
class AboutService extends LogicService<AboutService.Query, AboutService.About> {

    record Query() {
    }

    record About(List<String> systems, List<String> rules) {
    }

    private final About about;

    AboutService(CasebookSettings settings) {
        super(ServiceDescriptor.of("case.about", Query.class, About.class).exposed().roles("INVESTIGATOR", "CASE_READ").readOnly().build());
        this.about = new About(settings.systemIds(), settings.rules().stream().map(RuleSettings::code).toList());
    }

    @Override
    protected About execute(Query query, ExecutionContext context) {
        return about;
    }
}
