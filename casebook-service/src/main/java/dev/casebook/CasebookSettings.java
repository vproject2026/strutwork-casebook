package dev.casebook;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import tools.jackson.core.JsonPointer;

/**
 * Which systems to ask and what counts as a mismatch. Nothing else in Casebook knows the business it works for.
 *
 * @param systems two or more systems that each know part of the truth
 * @param rules   the mismatches to look for, reported in this order
 */
@ConfigurationProperties("casebook")
public record CasebookSettings(@DefaultValue List<SystemSettings> systems, @DefaultValue List<RuleSettings> rules) {

    /** Built in for every system, so a field cannot have these names. */
    static final Set<String> BUILT_IN = Set.of("found", "says");
    private static final Pattern NAME = Pattern.compile("[a-z][a-zA-Z0-9]{0,30}");

    public CasebookSettings {
        require(systems.size() >= 2 && !rules.isEmpty(),
                "Configure at least two casebook.systems and one of casebook.rules, in casebook.yml or the file named by CASEBOOK_CONFIG");
        Set<String> ids = new HashSet<>();
        for (SystemSettings system : systems) {
            require(NAME.matcher(system.id()).matches() && !system.id().equals(BlackboardAdapter.ID), "Not a usable system id: " + system.id());
            require(ids.add(system.id()), "Two systems are called " + system.id());
        }
        Set<String> codes = new HashSet<>();
        for (RuleSettings rule : rules) {
            require(rule.code() != null && rule.code().matches("[A-Z][A-Z0-9_]{0,60}") && !rule.code().equals(CaseFiles.CONSISTENT), "Not a usable rule code: " + rule.code());
            require(codes.add(rule.code()), "Two rules are called " + rule.code());
            require(!rule.systems().isEmpty() && ids.containsAll(rule.systems()), "Rule " + rule.code() + " must name configured systems: " + rule.systems());
            require(rule.when() != null && rule.says() != null && rule.advice() != null, "Rule " + rule.code() + " needs when, says and advice");
        }
        systems = List.copyOf(systems);
        rules = List.copyOf(rules);
    }

    /**
     * One HTTP JSON endpoint. {@code {reference}} in the path, the query and the body stands for the case reference.
     *
     * @param url          base address, such as {@code http://orders:8080}
     * @param query        query parameters
     * @param headers      sent with every call, for example credentials
     * @param body         JSON text for a POST
     * @param found        JSON Pointer that is false, null or past the end of a list when the system has no record; without it, a 404 says so
     * @param notFoundText text that a 404 must contain to count as "no record", so that a wrong address is not mistaken for one
     * @param fields       name used in rules to JSON Pointer; a pointer that ends in {@code ?} may be missing from the answer
     */
    public record SystemSettings(String id, String url, @DefaultValue("GET") String method, String path, @DefaultValue Map<String, String> query,
                                 @DefaultValue Map<String, String> headers, String body, String found, String notFoundText,
                                 @DefaultValue Map<String, String> fields) {

        public SystemSettings {
            require(id != null && url != null && !url.isBlank() && path != null && path.startsWith("/"), "System " + id + " needs an id, a url and a path that starts with /");
            require(Set.of("GET", "POST").contains(method), "System " + id + " must use GET or POST");
            require((path + query + body).contains("{reference}"), "System " + id + " never uses {reference}");
            require(!fields.isEmpty(), "System " + id + " has no fields");
            for (Map.Entry<String, String> field : fields.entrySet()) {
                require(NAME.matcher(field.getKey()).matches() && !BUILT_IN.contains(field.getKey()), "System " + id + ": not a usable field name: " + field.getKey());
                pointer(id, field.getValue().replaceFirst("\\?$", ""));
            }
            if (found != null) {
                pointer(id, found);
            }
        }

        private static void pointer(String id, String text) {
            try {
                require(!text.isEmpty(), "System " + id + " has an empty JSON Pointer");
                JsonPointer.compile(text);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("System " + id + ": not a JSON Pointer: " + text, e);
            }
        }
    }

    /**
     * @param code    fixed name of the mismatch
     * @param systems whose answers it rests on; the rule can read no others
     * @param when    Spring expression over {@code system.field}, true when something is wrong
     * @param says    what is wrong; expressions go between braces
     * @param advice  what a person should do about it; expressions go between braces
     */
    public record RuleSettings(String code, @DefaultValue List<String> systems, String when, String says, String advice) {
    }

    List<String> systemIds() {
        return systems.stream().map(SystemSettings::id).toList();
    }

    private static void require(boolean valid, String problem) {
        if (!valid) {
            throw new IllegalArgumentException(problem);
        }
    }
}
