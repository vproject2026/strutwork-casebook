package dev.casebook;

import dev.casebook.CasebookSettings.RuleSettings;
import dev.casebook.CasebookSettings.SystemSettings;
import dev.strutwork.core.error.SystemException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConfiguredRulesTest {

    @Test
    void theHotelExampleNeedsNoCode() {
        ConfiguredRules rules = new ConfiguredRules(Examples.load("bookings.yml"));
        List<Finding> findings = rules.examine(evidence("booking", "{\"found\":true,\"status\":\"CONFIRMED\",\"total\":6100.0,\"currency\":\"INR\"}", "invoice", "{\"found\":false}"));
        assertThat(findings).extracting(Finding::code).containsExactly("STAY_NOT_INVOICED");
        assertThat(findings.getFirst().statement()).isEqualTo("The booking is confirmed, but the invoice system has no record of it.");
        assertThat(rules.examine(evidence("booking", "{\"found\":true,\"status\":\"CONFIRMED\",\"total\":10,\"currency\":\"INR\"}", "invoice", "{\"found\":true,\"status\":\"PAID\",\"amount\":10.0}")))
                .as("10 and 10.0 are the same amount").isEmpty();
    }

    @Test
    void numbersSentAsTextCanBeCompared() {
        assertThat(examine("#number(a.total) > b.total", "{\"found\":true,\"total\":\"12.50\"}", "{\"found\":true,\"total\":12}")).hasSize(1);
    }

    @Test
    void aMisspeltNameStopsTheStart() {
        for (String when : List.of("a.totl == 1", "b.total == 1 or c.total == 1", "total == 1", "a == null", "a.total ==", "a.total.x == 1", "(a.total > 1) ? a.oops : false")) {
            assertThatThrownBy(() -> rules(when, List.of("a", "b"))).as(when).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> rules("b.total == 1", List.of("a"))).as("not among its systems").isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void expressionsCannotReachJava() {
        for (String when : List.of("T(java.lang.Runtime).getRuntime() != null", "new java.io.File('x') != null", "a.total.getClass() != null", "'x'.getClass() != null")) {
            assertThatThrownBy(() -> examine(when, "{\"found\":true,\"total\":1}", "{\"found\":true,\"total\":1}")).as(when)
                    .isInstanceOfAny(SystemException.class, IllegalArgumentException.class);
        }
    }

    @Test
    void aRuleThatCannotBeAppliedIsAnErrorAndNotAnAgreement() {
        assertThatThrownBy(() -> examine("a.total - b.total > 1", "{\"found\":false}", "{\"found\":true,\"total\":1}")).isInstanceOf(SystemException.class)
                .hasMessageContaining("RULE");
    }

    private static List<Finding> examine(String when, String a, String b) {
        return rules(when, List.of("a", "b")).examine(evidence("a", a, "b", b));
    }

    private static ConfiguredRules rules(String when, List<String> systems) {
        List<SystemSettings> both = List.of(system("a"), system("b"));
        return new ConfiguredRules(new CasebookSettings(both, List.of(new RuleSettings("RULE", systems, when, "Wrong", "Fix it"))));
    }

    private static SystemSettings system(String id) {
        return new SystemSettings(id, "http://localhost:1", "GET", "/{reference}", Map.of(), Map.of(), null, null, null, Map.of("total", "/total"));
    }

    private static Evidence evidence(String first, String firstFacts, String second, String secondFacts) {
        return new Evidence(Map.of(first, JsonMapper.shared().readTree(firstFacts), second, JsonMapper.shared().readTree(secondFacts)));
    }
}
