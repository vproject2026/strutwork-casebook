package dev.casebook;

import dev.casebook.Board.Anchors;
import dev.casebook.Board.Item;
import dev.casebook.CaseView.State;
import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.Outcome;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.IntStream;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Brings a case's board in line with what the source systems say now.
 *
 * <p>The board is the only state. Each run compares it with the facts and writes the difference, so a run that dies half-way
 * is finished by the next one. Old records are withdrawn before new ones are written. The board reopens a decision as soon
 * as part of its basis is withdrawn, so at no point does an active decision rest on facts that are gone.
 */
@Component
class CaseFiles {

    private static final List<String> CONSTRAINTS = List.of(
            "Never treat a system that did not answer as a system that said no",
            "Every observation quotes what its source system answered",
            "Recommend only: never change a source system");
    static final String CONSISTENT = "CONSISTENT";
    private static final int REMEMBERED_RUNS = 10_000;

    private final Ledger ledger;
    private final List<Investigator> investigators;
    private final List<String> systems;
    private final Path evidenceDir;
    private final JsonMapper canonical = JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();
    private final ReentrantLock[] locks = IntStream.range(0, 64).mapToObj(i -> new ReentrantLock()).toArray(ReentrantLock[]::new);
    private final AtomicLong tickets = new AtomicLong();
    private final Map<String, Long> newestRun = Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > REMEMBERED_RUNS;
        }
    });

    CaseFiles(Ledger ledger, List<Investigator> investigators, CasebookSettings casebook, BlackboardSettings settings) {
        this.ledger = ledger;
        this.investigators = List.copyOf(investigators);
        this.systems = casebook.systemIds();
        this.evidenceDir = settings.evidenceDir();
    }

    /** Taken before the sources are asked. Of two runs at once, only the one that asked last may have the last word. */
    long takeTicket() {
        return tickets.incrementAndGet();
    }

    CaseView view(String reference, ExecutionContext context) {
        String board = boardId(reference);
        Board now = ledger.read(board, context).orElseThrow(() -> BusinessException.notFound("NO_CASE", "This reference has not been investigated"));
        return describe(reference, now, ledger.verify(board, context));
    }

    /** @param answers one entry for each system that answered; a missing one was unreachable */
    CaseView update(String reference, long ticket, Map<String, JsonNode> answers, ExecutionContext context) {
        String board = boardId(reference);
        return locked(board, context, () -> {
            if (newestRun.getOrDefault(board, 0L) > ticket) {
                return view(reference, context);
            }
            boolean complete = answers.size() == systems.size();
            if (complete && answers.values().stream().noneMatch(fact -> fact.path("found").asBoolean(false))
                    && ledger.read(board, context).isEmpty()) {
                throw BusinessException.notFound("UNKNOWN_REFERENCE", "None of the systems knows this reference");
            }
            ledger.open(board, "Do the " + names() + " systems agree about " + reference + "?", CONSTRAINTS, context);
            Run run = new Run(board, reference, context);
            run.recordFacts(answers);
            run.withdrawUnfoundedFindings();
            if (complete) {
                run.decide(run.recordFindings(new Evidence(answers)));
            }
            newestRun.put(board, ticket);
            return view(reference, context);
        });
    }

    /** Anyone who doubts a record says so here. The board then reopens the decision that rests on it. */
    CaseView challenge(String reference, String recordId, String reason, ExecutionContext context) {
        String board = boardId(reference);
        return locked(board, context, () -> {
            Board now = ledger.read(board, context).orElseThrow(() -> BusinessException.notFound("NO_CASE", "This reference has not been investigated"));
            Item target = now.find(recordId).filter(item -> item.status().equals("active") && Set.of("observation", "claim", "decision").contains(item.type()))
                    .orElseThrow(() -> new BusinessException("NOT_CHALLENGEABLE", "Only an active observation, claim or decision can be challenged"));
            ledger.write(board, "challenge:" + target.id() + ":" + now.revision(),
                    Map.of("action", "challenge", "record_id", target.id(), "content", reason), context);
            return view(reference, context);
        });
    }

    /** Settles a challenge in favour of the record. The next investigation makes the decision again. */
    CaseView answer(String reference, String challengeId, String reason, ExecutionContext context) {
        String board = boardId(reference);
        return locked(board, context, () -> {
            Board now = ledger.read(board, context).orElseThrow(() -> BusinessException.notFound("NO_CASE", "This reference has not been investigated"));
            now.find(challengeId).filter(item -> item.type().equals("challenge") && item.isCurrent())
                    .orElseThrow(() -> new BusinessException("NOT_OPEN", "This is not an open challenge"));
            ledger.write(board, "answer:" + challengeId, Map.of("action", "resolve", "record_id", challengeId, "content", reason), context);
            return view(reference, context);
        });
    }

    /** One pass over one board. Reads the board again after each group of writes, so later steps see what is really there. */
    private final class Run {

        private final String board;
        private final String reference;
        private final ExecutionContext context;
        private Board now;

        Run(String board, String reference, ExecutionContext context) {
            this.board = board;
            this.reference = reference;
            this.context = context;
            refresh();
        }

        void recordFacts(Map<String, JsonNode> answers) {
            retireUnknownSystems();
            for (String source : systems) {
                JsonNode answer = answers.get(source);
                if (answer == null) {
                    openQuestion(source);
                } else {
                    closeQuestion(source);
                    recordFact(source, answer);
                }
            }
            refresh();
        }

        /** The configuration may have lost a system since the last run. What it said no longer counts. */
        private void retireUnknownSystems() {
            for (Item item : now.records()) {
                if (item.isCurrent() && item.type().equals("observation") && item.anchored(Anchors.SOURCE).filter(id -> !systems.contains(id)).isPresent()) {
                    withdraw(item);
                } else if (item.isCurrent() && item.type().equals("question") && item.anchored(Anchors.UNREACHABLE).filter(id -> !systems.contains(id)).isPresent()) {
                    write("retired:" + item.id(), Map.of("action", "resolve", "record_id", item.id(), "content", "This system is no longer asked."));
                }
            }
        }

        private void openQuestion(String source) {
            String anchor = Anchors.UNREACHABLE + source;
            if (now.current("question", anchor).isEmpty()) {
                write("question:" + source + ":" + now.lastId("question", anchor), Map.of("type", "question", "anchors", List.of(anchor),
                        "content", "What does the " + source + " system say? It did not answer."));
            }
        }

        private void closeQuestion(String source) {
            now.current("question", Anchors.UNREACHABLE + source).ifPresent(question ->
                    write("answered:" + question.id(), Map.of("action", "resolve", "record_id", question.id(),
                            "content", "The " + source + " system answers again.")));
        }

        private void recordFact(String source, JsonNode answer) {
            String quote = canonicalText(answer);
            String hash = hash(quote);
            String anchor = Anchors.SOURCE + source;
            Optional<Item> known = now.current("observation", anchor);
            // Written even when nothing changed: the file must hold what the source says, or its quote stops matching.
            String file = saveEvidence(source, quote, hash);
            if (known.isPresent() && known.get().anchors().contains(Anchors.FACT + hash)) {
                return;
            }
            known.ifPresent(this::withdraw);
            String last = now.lastId("observation", anchor);
            Map<String, Object> fields = new TreeMap<>(Map.of("type", "observation", "standing", "established",
                    "content", new Evidence(Map.of(source, answer)).say(source).replaceFirst("^the", "The") + ".",
                    "anchors", List.of(anchor, Anchors.FACT + hash),
                    "provenance", Map.of("source_id", file, "quote", quote, "verification_status", "verified")));
            if (!last.equals("none")) {
                fields.put("links", List.of(Map.of("target_id", last, "kind", "supersedes")));
            }
            write("observation:" + source + ":" + last + ":" + hash, fields);
        }

        /** A finding goes as soon as one of its facts goes, even if another system is silent and no new finding can be made. */
        void withdrawUnfoundedFindings() {
            boolean changed = false;
            for (Item claim : findings()) {
                if (!claim.basis().stream().allMatch(id -> now.find(id).filter(Item::isCurrent).isPresent())) {
                    withdraw(claim);
                    changed = true;
                }
            }
            if (changed) {
                refresh();
            }
        }

        List<Finding> recordFindings(Evidence evidence) {
            List<Finding> found = investigators.stream().flatMap(investigator -> investigator.examine(evidence).stream()).toList();
            // Compared by text and basis as well, so that a changed rule replaces the finding it once made.
            Set<String> wanted = new LinkedHashSet<>(found.stream().map(finding -> identity(finding.code(), finding.statement(), basis(finding))).toList());
            List<Item> outdated = findings().stream()
                    .filter(claim -> !wanted.contains(identity(claim.anchored(Anchors.FINDING).orElse(""), claim.content(), claim.basis()))).toList();
            outdated.forEach(this::withdraw);
            if (!outdated.isEmpty()) {
                refresh();
            }
            for (Finding finding : found) {
                String anchor = Anchors.FINDING + finding.code();
                List<String> basis = basis(finding);
                if (now.current("claim", anchor).isEmpty()) {
                    write("claim:" + finding.code() + ":" + now.lastId("claim", anchor) + ":" + String.join(",", basis),
                            Map.of("type", "claim", "standing", "derived", "content", finding.statement(), "anchors", List.of(anchor),
                                    "closure_basis", basis, "links", basis.stream().map(id -> Map.of("target_id", id, "kind", "supports")).toList()));
                }
            }
            refresh();
            return found;
        }

        private List<String> basis(Finding finding) {
            return systems.stream().filter(finding.systems()::contains).map(this::observation).toList();
        }

        private static String identity(String code, String statement, List<String> basis) {
            return String.join("\n", code, statement, basis.toString());
        }

        void decide(List<Finding> found) {
            List<String> basis = new ArrayList<>();
            for (String source : systems) {
                basis.add(observation(source));
            }
            findings().forEach(claim -> basis.add(claim.id()));
            Optional<Item> known = now.current("decision", Anchors.DECISION);
            boolean disputed = known.filter(Item::isDisputed).isPresent()
                    || basis.stream().anyMatch(id -> now.find(id).filter(Item::isDisputed).isPresent());
            if (disputed) {
                return;
            }
            List<String> anchors = new ArrayList<>(List.of(Anchors.DECISION));
            String content;
            if (found.isEmpty()) {
                anchors.add(Anchors.VERDICT + CONSISTENT);
                content = "The " + names() + " systems agree about " + reference + ". Nothing to do.";
            } else {
                found.forEach(finding -> anchors.add(Anchors.VERDICT + finding.code()));
                found.forEach(finding -> anchors.add(Anchors.ADVICE + finding.advice()));
                content = String.join(" ", found.stream().map(Finding::statement).toList());
            }
            if (known.filter(item -> item.status().equals("active") && Set.copyOf(item.basis()).equals(Set.copyOf(basis))
                    && Set.copyOf(item.anchors()).equals(Set.copyOf(anchors))).isPresent()) {
                return;
            }
            known.ifPresent(this::withdraw);
            write("decision:" + now.lastId("decision", Anchors.DECISION) + ":" + hash(String.join(",", basis)),
                    Map.of("type", "decision", "standing", "derived", "content", content, "anchors", anchors, "closure_basis", basis));
        }

        private List<Item> findings() {
            return now.records().stream().filter(item -> item.type().equals("claim") && item.isCurrent() && item.anchored(Anchors.FINDING).isPresent()).toList();
        }

        private String observation(String source) {
            return now.current("observation", Anchors.SOURCE + source).orElseThrow(() -> new SystemException(Outcome.SYSTEM_ERROR,
                    "BOARD_CHANGED", "Another writer removed the " + source + " observation; investigate again", null)).id();
        }

        private void withdraw(Item item) {
            write("withdraw:" + item.id(), Map.of("action", "withdraw", "record_id", item.id()));
        }

        private void write(String key, Map<String, Object> fields) {
            ledger.write(board, key, fields, context);
        }

        private void refresh() {
            now = ledger.read(board, context).orElseThrow();
        }

        private String saveEvidence(String source, String quote, String hash) {
            String name = board + "/" + source + "-" + hash + ".json";
            Path file = evidenceDir.resolve(name);
            String text = "{\"system\":\"" + source + "\",\"reference\":\"" + reference + "\",\"answer\":" + quote + "}\n";
            try {
                if (!Files.exists(file) || !Files.readString(file).equals(text)) {
                    Files.createDirectories(file.getParent());
                    Path temporary = Files.createTempFile(file.getParent(), "new-", ".tmp");
                    Files.writeString(temporary, text);
                    Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Could not save evidence " + name, e);
            }
            return name;
        }
    }

    private static CaseView describe(String reference, Board board, Map<String, String> checks) {
        Optional<Item> decision = board.current("decision", Anchors.DECISION);
        List<String> verdicts = decision.map(item -> values(item, Anchors.VERDICT)).orElse(List.of());
        List<String> unreachable = board.openQuestions().stream().map(item -> item.anchored(Anchors.UNREACHABLE).orElseThrow()).toList();
        List<Item> used = board.records().stream()
                .filter(item -> item.isCurrent() && (item.anchored(Anchors.SOURCE).isPresent() || item.anchored(Anchors.FINDING).isPresent()
                        || item.anchors().contains(Anchors.DECISION))).toList();
        List<String> doubted = used.stream().filter(Item::isDisputed).map(Item::id).toList();
        List<String> unproven = used.stream().filter(item -> item.type().equals("observation") && !"verified".equals(checks.get(item.id())))
                .map(Item::id).toList();

        State state;
        String summary;
        if (!doubted.isEmpty()) {
            state = State.UNDER_REVIEW;
            summary = "Challenged: " + String.join(", ", doubted) + ". No decision until the challenge is answered.";
        } else if (!unproven.isEmpty()) {
            state = State.UNDER_REVIEW;
            summary = "The evidence for " + String.join(", ", unproven) + " no longer matches what was recorded.";
        } else if (!unreachable.isEmpty()) {
            state = State.INCONCLUSIVE;
            summary = "No answer from: " + String.join(", ", unreachable) + ". Silence is not evidence, so nothing was decided.";
        } else if (decision.filter(item -> item.status().equals("active")).isPresent()) {
            state = State.DECIDED;
            summary = decision.get().content();
        } else {
            state = State.REOPENED;
            summary = "The facts behind the last decision changed. Investigate again.";
        }
        boolean decided = state == State.DECIDED;
        return new CaseView(reference, state, decided ? verdicts : List.of(), decided ? List.of() : verdicts, summary,
                decided ? values(decision.get(), Anchors.ADVICE) : List.of(), unreachable, unproven.isEmpty(), board.revision(),
                board.records().stream().map(item -> new CaseView.Entry(item.id(), item.type(), item.status(), item.content(), item.basis(),
                        item.targetIds(), item.quote(), item.sourceId(), checks.getOrDefault(item.id(), ""))).toList());
    }

    private static List<String> values(Item item, String prefix) {
        return item.anchors().stream().filter(anchor -> anchor.startsWith(prefix)).map(anchor -> anchor.substring(prefix.length())).toList();
    }

    /** Some file systems ignore case, so a reference with small letters also gets a hash to stay apart from its look-alikes. */
    private static String boardId(String reference) {
        String lower = reference.toLowerCase(Locale.ROOT);
        return "case-" + (reference.equals(reference.toUpperCase(Locale.ROOT)) ? reference : lower + "-" + hash(reference));
    }

    /** Such as "order, payment and stock". */
    private String names() {
        return String.join(", ", systems.subList(0, systems.size() - 1)) + " and " + systems.getLast();
    }

    private String canonicalText(JsonNode answer) {
        // Trees keep the order they arrived in; maps are sorted. The same facts must give the same text.
        return canonical.writeValueAsString(canonical.treeToValue(answer, Object.class));
    }

    private static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)), 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private interface Work {
        CaseView run();
    }

    private CaseView locked(String board, ExecutionContext context, Work work) {
        ReentrantLock lock = locks[Math.floorMod(board.hashCode(), locks.length)];
        boolean held = false;
        try {
            held = lock.tryLock(context.remaining().toMillis(), TimeUnit.MILLISECONDS);
            if (!held) {
                throw new SystemException(Outcome.TIMEOUT, "CASE_BUSY", "Another investigation of this case is still running", null);
            }
            return work.run();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SystemException(Outcome.TIMEOUT, "INTERRUPTED", "The investigation was interrupted", e);
        } finally {
            if (held) {
                lock.unlock();
            }
        }
    }
}
