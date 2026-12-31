package dev.casebook;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/** A board as it was at one revision. */
record Board(int revision, List<Item> records) {

    record Item(String id, String type, String status, String content, String standing, List<String> anchors, List<String> targetIds,
                List<String> basis, String sourceId, String quote) {

        /** In use: neither withdrawn nor resolved. A disputed or reopened record is still the current one. */
        boolean isCurrent() {
            return !status.equals("withdrawn") && !status.equals("resolved");
        }

        boolean isDisputed() {
            return status.equals("disputed");
        }

        boolean is(String wantedType, String anchor) {
            return type.equals(wantedType) && anchors.contains(anchor);
        }

        /** The rest of the first anchor that starts with {@code prefix}. */
        Optional<String> anchored(String prefix) {
            return anchors.stream().filter(anchor -> anchor.startsWith(prefix)).map(anchor -> anchor.substring(prefix.length())).findFirst();
        }
    }

    Optional<Item> find(String id) {
        return records.stream().filter(item -> item.id().equals(id)).findFirst();
    }

    /** Newest record of this kind that is still in use. */
    Optional<Item> current(String type, String anchor) {
        return newest(item -> item.is(type, anchor) && item.isCurrent());
    }

    /**
     * Id of the newest record of this kind in any state, or "none". It goes into the key of the record that follows it:
     * a step repeated after a crash then has the same key, and a value that comes back later has a new one.
     */
    String lastId(String type, String anchor) {
        return newest(item -> item.is(type, anchor)).map(Item::id).orElse("none");
    }

    List<Item> openQuestions() {
        return records.stream().filter(item -> item.type().equals("question") && item.anchored(Anchors.UNREACHABLE).isPresent() && item.isCurrent()).toList();
    }

    private Optional<Item> newest(Predicate<Item> wanted) {
        return records.stream().filter(wanted).reduce((first, second) -> second);
    }

    /** Labels that Casebook puts on its own records, to find them again. */
    static final class Anchors {
        static final String SOURCE = "source:";
        static final String FACT = "fact:";
        static final String FINDING = "finding:";
        static final String UNREACHABLE = "unreachable:";
        static final String DECISION = "case-decision";
        static final String VERDICT = "verdict:";
        static final String ADVICE = "advice:";

        private Anchors() {
        }
    }
}
