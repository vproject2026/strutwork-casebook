package dev.casebook;

import dev.casebook.CaseView.Entry;
import dev.casebook.CaseView.State;
import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.Principal;
import dev.strutwork.core.service.IntegrationGateway;
import dev.strutwork.core.spi.ResilienceGuard;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Runs against the real Blackboard server, not a mock. */
class CaseFilesTest {

    private static final String PLACED = "{\"found\":true,\"status\":\"PLACED\",\"amountCents\":5000}";
    private static final String CAPTURED = "{\"found\":true,\"status\":\"CAPTURED\",\"amountCents\":5000}";
    private static final String REFUNDED = "{\"found\":true,\"status\":\"REFUNDED\",\"amountCents\":5000}";
    private static final String RESERVED = "{\"found\":true,\"status\":\"RESERVED\",\"quantity\":1}";
    private static final String RELEASED = "{\"found\":true,\"status\":\"RELEASED\",\"quantity\":1}";
    private static final String NOTHING = "{\"found\":false,\"status\":null}";

    @TempDir
    private Path directory;
    private BlackboardSettings settings;
    private BlackboardAdapter adapter;
    private CrashingLedger ledger;
    private CaseFiles cases;

    @BeforeEach
    void start() throws Exception {
        settings = new BlackboardSettings("node", Path.of("../vendor/blackboard-mcp/index.mjs"), directory.resolve("boards"), directory.resolve("evidence"));
        adapter = new BlackboardAdapter(settings);
        ledger = new CrashingLedger(new IntegrationGateway(List.of(adapter), new DirectGuard()));
        cases = newCases();
    }

    @AfterEach
    void stop() {
        adapter.close();
    }

    @Test
    void agreementIsConsistent() {
        CaseView view = investigate("A", PLACED, CAPTURED, RESERVED);
        assertThat(view.state()).isEqualTo(State.DECIDED);
        assertThat(view.verdicts()).containsExactly("CONSISTENT");
        assertThat(view.advice()).isEmpty();
        assertThat(view.evidenceVerified()).isTrue();
    }

    @Test
    void severalProblemsAreAllReported() {
        CaseView view = investigate("A", NOTHING, CAPTURED, RESERVED);
        assertThat(view.verdicts()).containsExactly("CHARGED_WITHOUT_ORDER", "STOCK_LEAK");
        assertThat(view.advice()).hasSize(2);
    }

    @Test
    void theOtherMismatchesAreFound() {
        assertThat(investigate("A", PLACED, REFUNDED, RESERVED).verdicts()).containsExactly("ORDER_WITHOUT_PAYMENT");
        assertThat(investigate("B", PLACED, CAPTURED, RELEASED).verdicts()).containsExactly("ORDER_WITHOUT_STOCK");
        CaseView view = investigate("C", PLACED, CAPTURED.replace("5000", "4500"), RESERVED);
        assertThat(view.verdicts()).containsExactly("AMOUNT_MISMATCH");
        assertThat(view.advice()).containsExactly("Collect the missing 5.00.");
    }

    @Test
    void sameFactsWriteNothing() {
        CaseView first = investigate("A", NOTHING, CAPTURED, RELEASED);
        CaseView second = investigate("A", "{\"status\":null,\"found\":false}", CAPTURED, RELEASED);
        assertThat(second).isEqualTo(first);
    }

    @Test
    void changedFactsReplaceTheDecisionAndKeepTheHistory() {
        investigate("A", NOTHING, CAPTURED, RELEASED);
        CaseView view = investigate("A", NOTHING, REFUNDED, RELEASED);
        assertThat(view.verdicts()).containsExactly("CONSISTENT");
        assertThat(active(view, "decision")).hasSize(1);
        assertThat(active(view, "claim")).isEmpty();
        assertThat(active(view, "observation")).hasSize(3);
        assertThat(view.records()).filteredOn(entry -> entry.status().equals("withdrawn")).extracting(Entry::type)
                .containsExactlyInAnyOrder("observation", "claim", "decision");

        // The old value comes back: it must be recorded again, not mistaken for the first time.
        assertThat(investigate("A", NOTHING, CAPTURED, RELEASED).verdicts()).containsExactly("CHARGED_WITHOUT_ORDER");
    }

    @Test
    void silenceIsNotEvidence() {
        CaseView down = investigate("A", PLACED, null, RESERVED);
        assertThat(down.state()).isEqualTo(State.INCONCLUSIVE);
        assertThat(down.verdicts()).isEmpty();
        assertThat(down.unreachable()).containsExactly("payment");
        assertThat(active(down, "decision")).isEmpty();
        assertThat(investigate("A", PLACED, null, RESERVED)).isEqualTo(down);

        CaseView up = investigate("A", PLACED, CAPTURED, RESERVED);
        assertThat(up.verdicts()).containsExactly("CONSISTENT");
        assertThat(up.unreachable()).isEmpty();

        CaseView downAgain = investigate("A", PLACED, null, RESERVED);
        assertThat(downAgain.state()).isEqualTo(State.INCONCLUSIVE);
        assertThat(downAgain.previousVerdicts()).containsExactly("CONSISTENT");
    }

    @Test
    void aChangeSeenDuringAnOutageRemovesTheFindingThatRestedOnIt() {
        investigate("A", NOTHING, CAPTURED, RELEASED);
        CaseView view = investigate("A", PLACED, null, RELEASED);
        assertThat(view.state()).isEqualTo(State.INCONCLUSIVE);
        assertThat(active(view, "claim")).isEmpty();
        assertThat(active(view, "decision")).isEmpty();
    }

    @Test
    void aChallengeStopsTheDecisionUntilItIsAnswered() {
        CaseView view = investigate("A", NOTHING, CAPTURED, RELEASED);
        String payment = active(view, "observation").get(1).id();
        CaseView challenged = cases.challenge("A", payment, "The payment provider reported a delay", context());
        assertThat(challenged.state()).isEqualTo(State.UNDER_REVIEW);
        assertThat(challenged.previousVerdicts()).containsExactly("CHARGED_WITHOUT_ORDER");
        assertThat(investigate("A", NOTHING, CAPTURED, RELEASED).state()).isEqualTo(State.UNDER_REVIEW);
        assertThatThrownBy(() -> cases.challenge("A", payment, "Again", context())).isInstanceOf(BusinessException.class);

        String challenge = challenged.records().stream().filter(entry -> entry.type().equals("challenge")).findFirst().orElseThrow().id();
        assertThat(cases.answer("A", challenge, "Checked by hand", context()).state()).isEqualTo(State.REOPENED);
        CaseView again = investigate("A", NOTHING, CAPTURED, RELEASED);
        assertThat(again.verdicts()).containsExactly("CHARGED_WITHOUT_ORDER");
        assertThat(active(again, "decision")).hasSize(1);
    }

    @Test
    void aChallengedDecisionIsMootOnceTheFactsChange() {
        CaseView view = investigate("A", NOTHING, CAPTURED, RELEASED);
        cases.challenge("A", active(view, "decision").getFirst().id(), "Looks wrong", context());
        assertThat(investigate("A", NOTHING, CAPTURED, RELEASED).state()).isEqualTo(State.UNDER_REVIEW);
        assertThat(investigate("A", NOTHING, REFUNDED, RELEASED).verdicts()).containsExactly("CONSISTENT");
    }

    @Test
    void editedEvidenceIsNoticed() throws Exception {
        investigate("A", NOTHING, CAPTURED, RELEASED);
        try (Stream<Path> files = Files.list(settings.evidenceDir().resolve("case-A"))) {
            Path payment = files.filter(file -> file.getFileName().toString().startsWith("payment")).findFirst().orElseThrow();
            Files.writeString(payment, Files.readString(payment).replace("5000", "1"));
        }
        CaseView view = cases.view("A", context());
        assertThat(view.evidenceVerified()).isFalse();
        assertThat(view.state()).isEqualTo(State.UNDER_REVIEW);
        assertThat(view.verdicts()).isEmpty();
    }

    @Test
    void theRunThatAskedLastHasTheLastWord() {
        long slow = cases.takeTicket();
        CaseView fresh = investigate("A", NOTHING, REFUNDED, RELEASED);
        assertThat(cases.update("A", slow, answers(NOTHING, CAPTURED, RELEASED), context())).isEqualTo(fresh);
    }

    @Test
    void anOrderNobodyKnowsLeavesNoBoardBehind() {
        assertThatThrownBy(() -> investigate("A", NOTHING, NOTHING, NOTHING)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> cases.view("A", context())).isInstanceOf(BusinessException.class);
    }

    /**
     * Stops at every single write in turn, both just before it and just after it, then investigates again.
     * The case must end exactly like one that was never interrupted, with nothing recorded twice.
     */
    @Test
    void aCrashAtAnyWriteIsRepairedByTheNextRun() {
        investigate("CLEAN", NOTHING, CAPTURED, RESERVED);
        ledger.writes = 0;
        List<String> expected = shape(investigate("CLEAN", PLACED, REFUNDED, RELEASED));
        int writes = ledger.writes;
        assertThat(writes).isGreaterThan(8);

        for (int stop = 1; stop <= writes; stop++) {
            for (boolean after : new boolean[] {false, true}) {
                String reference = "CRASH-" + stop + (after ? "-AFTER" : "-BEFORE");
                investigate(reference, NOTHING, CAPTURED, RESERVED);
                ledger.crashAt(stop, after);
                assertThatThrownBy(() -> investigate(reference, PLACED, REFUNDED, RELEASED)).isInstanceOf(Crash.class);
                ledger.crashAt(0, false);

                CaseView halfway = cases.view(reference, context());
                List<String> current = halfway.records().stream().filter(entry -> entry.status().equals("active")).map(Entry::id).toList();
                assertThat(active(halfway, "decision")).as(reference).allSatisfy(decision -> assertThat(current).containsAll(decision.basis()));

                cases = newCases();
                assertThat(shape(investigate(reference, PLACED, REFUNDED, RELEASED))).as(reference).isEqualTo(expected);
            }
        }
    }

    @Test
    void aKilledServerIsReplaced() {
        CaseView before = investigate("A", NOTHING, CAPTURED, RELEASED);
        List<ProcessHandle> servers = ProcessHandle.current().children().filter(ProcessHandle::isAlive).toList();
        assertThat(servers).isNotEmpty();
        servers.forEach(ProcessHandle::destroyForcibly);
        assertThat(cases.view("A", context())).isEqualTo(before);
    }

    private CaseFiles newCases() {
        return new CaseFiles(ledger, List.of(new PaymentInvestigator(), new StockInvestigator()), settings);
    }

    private CaseView investigate(String reference, String order, String payment, String stock) {
        return cases.update(reference, cases.takeTicket(), answers(order, payment, stock), context());
    }

    private static Map<Source, JsonNode> answers(String order, String payment, String stock) {
        Map<Source, JsonNode> answers = new EnumMap<>(Source.class);
        String[] texts = {order, payment, stock};
        for (Source source : Source.values()) {
            if (texts[source.ordinal()] != null) {
                answers.put(source, JsonMapper.shared().readTree(texts[source.ordinal()]));
            }
        }
        return answers;
    }

    private static List<Entry> active(CaseView view, String type) {
        return view.records().stream().filter(entry -> entry.type().equals(type) && entry.status().equals("active")).toList();
    }

    /** Everything about a case except its name and the ids. */
    private static List<String> shape(CaseView view) {
        List<String> shape = new ArrayList<>(List.of(view.state().name(), view.verdicts().toString(), String.valueOf(view.evidenceVerified())));
        view.records().stream().map(entry -> entry.type() + " " + entry.status() + " " + entry.content()).sorted().forEach(shape::add);
        return shape;
    }

    private static ExecutionContext context() {
        return ExecutionContext.of("trace-0001", new Principal("test", Set.of("INVESTIGATOR")), "test", Duration.ofSeconds(30));
    }

    private static final class Crash extends RuntimeException {
    }

    private static final class CrashingLedger extends Ledger {

        private int writes;
        private int crashAt;
        private boolean after;

        CrashingLedger(IntegrationGateway gateway) {
            super(gateway);
        }

        void crashAt(int write, boolean afterIt) {
            writes = 0;
            crashAt = write;
            after = afterIt;
        }

        @Override
        String write(String board, String key, Map<String, Object> fields, ExecutionContext context) {
            boolean crash = ++writes == crashAt;
            if (crash && !after) {
                throw new Crash();
            }
            String id = super.write(board, key, fields, context);
            if (crash) {
                throw new Crash();
            }
            return id;
        }
    }

    /** Two attempts and nothing else, so tests see failures as they are. */
    private static final class DirectGuard implements ResilienceGuard {

        @Override
        public <T> T call(String name, CallMode mode, ExecutionContext context, Callable<T> action) {
            try {
                return action.call();
            } catch (RuntimeException first) {
                try {
                    return action.call();
                } catch (Exception second) {
                    throw new IllegalStateException(second);
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
