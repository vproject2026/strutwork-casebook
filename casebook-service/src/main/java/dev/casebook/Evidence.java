package dev.casebook;

import java.util.Map;
import tools.jackson.databind.JsonNode;

/** What each system said about one reference. Only complete evidence is examined: a silent system is never read as "no". */
record Evidence(Map<String, JsonNode> facts) {

    boolean isKnown(String system) {
        return facts.get(system).path("found").asBoolean(false);
    }

    /** Words for a finding, such as "the order system has no record of it". */
    String say(String system) {
        if (!isKnown(system)) {
            return "the " + system + " system has no record of it";
        }
        String status = facts.get(system).path("status").asString("");
        return status.isEmpty() ? "the " + system + " system has a record of it" : "the " + system + " is " + status;
    }
}
