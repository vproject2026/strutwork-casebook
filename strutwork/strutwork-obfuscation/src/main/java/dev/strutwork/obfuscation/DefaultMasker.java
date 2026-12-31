package dev.strutwork.obfuscation;

import dev.strutwork.core.model.Sensitive;
import dev.strutwork.core.spi.Masker;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationConfig;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.ser.BeanPropertyWriter;
import tools.jackson.databind.ser.ValueSerializerModifier;

/**
 * Masks in three passes: {@link Sensitive} annotations, well-known field names, then patterns in free text.
 * If a value cannot be rendered it is replaced by a placeholder, never logged raw.
 */
public final class DefaultMasker implements Masker {

    public static final Set<String> DEFAULT_NAMES = Set.of("password", "secret", "token", "accesstoken", "refreshtoken",
            "authorization", "apikey", "credential", "cardnumber", "cvv", "pin", "ssn", "aadhaar", "pan");

    private static final Pattern CARD = Pattern.compile("(?<![A-Za-z0-9])\\d(?:[ -]?\\d){12,18}(?![A-Za-z0-9])");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,255}\\.[A-Za-z]{2,24}");
    private static final Pattern BEARER = Pattern.compile("(?i)bearer\\s+[A-Za-z0-9._~+/=-]+");

    private final JsonMapper mapper;
    private final Set<String> names;
    private final int maxLength;

    public DefaultMasker(Collection<String> extraNames, int maxLength) {
        this.names = java.util.stream.Stream.concat(DEFAULT_NAMES.stream(), extraNames.stream())
                .map(DefaultMasker::normalize).collect(Collectors.toUnmodifiableSet());
        this.maxLength = maxLength;
        this.mapper = JsonMapper.builder()
                .addModule(new SimpleModule("strutwork-masking").setSerializerModifier(new SensitiveModifier()))
                .build();
    }

    @Override
    public String mask(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof CharSequence || value instanceof Enum<?>) {
            return limit(scrub(value.toString()));
        }
        try {
            return limit(mapper.writeValueAsString(redact(value)));
        } catch (RuntimeException e) {
            return "[unprintable " + value.getClass().getSimpleName() + "]";
        }
    }

    /** Masks a value but keeps its structure and full length. Throws when the value cannot be rendered. */
    public JsonNode redact(Object value) {
        // Copied, because a value that is already a tree would otherwise be changed for its owner too.
        return walk(mapper.<JsonNode>valueToTree(value).deepCopy());
    }

    private JsonNode walk(JsonNode node) {
        if (node instanceof ObjectNode object) {
            for (String field : List.copyOf(object.propertyNames())) {
                if (names.contains(normalize(field))) {
                    object.put(field, Masks.FULL);
                } else {
                    object.set(field, walk(object.get(field)));
                }
            }
            return object;
        }
        if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                array.set(i, walk(array.get(i)));
            }
            return array;
        }
        if (node.isString()) {
            return mapper.getNodeFactory().stringNode(scrub(node.stringValue()));
        }
        // Card numbers are sometimes sent as JSON numbers.
        if (node.isIntegralNumber() && node.asString().length() >= 13) {
            String text = node.asString();
            String scrubbed = scrub(text);
            return scrubbed.equals(text) ? node : mapper.getNodeFactory().stringNode(scrubbed);
        }
        return node;
    }

    private static String scrub(String text) {
        String result = CARD.matcher(text).replaceAll(m -> Matcher.quoteReplacement(
                Masks.isCardNumber(m.group()) ? Masks.last4(m.group()) : m.group()));
        result = EMAIL.matcher(result).replaceAll(m -> Matcher.quoteReplacement(Masks.email(m.group())));
        return BEARER.matcher(result).replaceAll("Bearer " + Matcher.quoteReplacement(Masks.FULL));
    }

    private String limit(String text) {
        return text.length() <= maxLength ? text : text.substring(0, maxLength) + "...[truncated]";
    }

    private static String normalize(String name) {
        return name.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
    }

    private static final class SensitiveModifier extends ValueSerializerModifier {
        @Override
        public List<BeanPropertyWriter> changeProperties(SerializationConfig config, BeanDescription.Supplier description,
                                                         List<BeanPropertyWriter> properties) {
            List<BeanPropertyWriter> result = new ArrayList<>(properties);
            for (BeanPropertyWriter property : result) {
                Sensitive sensitive = property.getAnnotation(Sensitive.class);
                if (sensitive != null) {
                    property.assignSerializer(new MaskingSerializer(sensitive.value()));
                }
            }
            return result;
        }
    }

    private static final class MaskingSerializer extends ValueSerializer<Object> {
        private final Sensitive.Style style;

        private MaskingSerializer(Sensitive.Style style) {
            this.style = style;
        }

        @Override
        public void serialize(Object value, JsonGenerator generator, SerializationContext context) {
            generator.writeString(switch (style) {
                case FULL -> Masks.FULL;
                case LAST4 -> Masks.last4(value.toString());
                case EMAIL -> Masks.email(value.toString());
            });
        }
    }
}
