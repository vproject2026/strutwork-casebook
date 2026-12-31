package dev.casebook;

import java.util.List;

/**
 * The state of a case, worked out from its board alone.
 *
 * @param verdicts         finding codes, or CONSISTENT; empty unless the state is DECIDED
 * @param previousVerdicts what the last decision said, when it no longer stands or cannot be confirmed right now
 * @param unreachable      systems that did not answer the last time they were asked
 * @param evidenceVerified true when every quote in use still matches its evidence file
 */
record CaseView(String reference, State state, List<String> verdicts, List<String> previousVerdicts, String summary, List<String> advice,
                List<String> unreachable, boolean evidenceVerified, int revision, List<Entry> records) {

    enum State {
        /** There is a decision and everything it rests on still stands. */
        DECIDED,
        /** A source system did not answer, so nothing new was decided. */
        INCONCLUSIVE,
        /** Somebody disputes a record, or a quote no longer matches its file. A person has to look. */
        UNDER_REVIEW,
        /** The basis changed and nobody has investigated since. */
        REOPENED
    }

    record Entry(String id, String type, String status, String content, List<String> basis, List<String> targets, String quote, String evidenceFile,
                 String evidenceCheck) {
    }
}
