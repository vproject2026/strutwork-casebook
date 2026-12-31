package dev.casebook;

import java.util.Map;
import tools.jackson.databind.JsonNode;

/** What each source system said about one order. Only complete evidence is examined: a silent system is never read as "no". */
record Evidence(Map<Source, JsonNode> facts) {

    boolean has(Source source, String status) {
        return status.equals(facts.get(source).path("status").asString(""));
    }

    boolean isKnown(Source source) {
        return facts.get(source).path("found").asBoolean(false);
    }

    long amountCents(Source source) {
        return facts.get(source).path("amountCents").asLong(0);
    }

    /** Words for a finding, such as "the order system has no record of it". */
    String say(Source source) {
        return isKnown(source) ? "the " + source.id() + " is " + facts.get(source).path("status").asString("in an unknown state")
                : "the " + source.id() + " system has no record of it";
    }
}
