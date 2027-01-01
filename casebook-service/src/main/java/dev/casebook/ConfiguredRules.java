package dev.casebook;

import dev.casebook.CasebookSettings.RuleSettings;
import dev.casebook.CasebookSettings.SystemSettings;
import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.model.Outcome;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.context.expression.MapAccessor;
import org.springframework.expression.EvaluationException;
import org.springframework.expression.Expression;
import org.springframework.expression.ParseException;
import org.springframework.expression.common.CompositeStringExpression;
import org.springframework.expression.common.TemplateParserContext;
import org.springframework.expression.spel.SpelNode;
import org.springframework.expression.spel.ast.CompoundExpression;
import org.springframework.expression.spel.ast.PropertyOrFieldReference;
import org.springframework.expression.spel.standard.SpelExpression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * The rules from the configuration. Expressions can compare and calculate, but cannot call Java or change anything. Every name in
 * them is checked at start, so a misspelt field stops Casebook instead of hiding a mismatch.
 */
@Component
class ConfiguredRules implements Investigator {

    private static final TemplateParserContext BRACES = new TemplateParserContext("{", "}");

    private record Rule(RuleSettings settings, Expression when, Expression says, Expression advice) {
    }

    private final Map<String, Set<String>> fields;
    private final List<Rule> rules;
    private final SimpleEvaluationContext context;

    ConfiguredRules(CasebookSettings settings) {
        this.fields = settings.systems().stream().collect(Collectors.toMap(SystemSettings::id, system -> system.fields().keySet()));
        this.rules = settings.rules().stream().map(this::compile).toList();
        this.context = SimpleEvaluationContext.forPropertyAccessors(new MapAccessor(false)).withAssignmentDisabled().build();
        try {
            context.setVariable("money", ConfiguredRules.class.getDeclaredMethod("money", Object.class));
            context.setVariable("number", ConfiguredRules.class.getDeclaredMethod("number", Object.class));
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public List<Finding> examine(Evidence evidence) {
        Map<String, Map<String, Object>> values = new HashMap<>();
        fields.forEach((system, names) -> values.put(system, values(evidence, system, names)));
        return rules.stream().filter(rule -> Boolean.TRUE.equals(evaluate(rule, rule.when(), values, Boolean.class)))
                .map(rule -> new Finding(rule.settings().code(), Set.copyOf(rule.settings().systems()),
                        sentence(evaluate(rule, rule.says(), values, String.class)), sentence(evaluate(rule, rule.advice(), values, String.class))))
                .toList();
    }

    private static Map<String, Object> values(Evidence evidence, String system, Set<String> names) {
        Map<String, Object> values = new HashMap<>();
        values.put("found", evidence.isKnown(system));
        values.put("says", evidence.say(system));
        for (String name : names) {
            JsonNode value = evidence.facts().get(system).path(name);
            values.put(name, value.isMissingNode() || value.isNull() ? null : value.isNumber() ? value.decimalValue()
                    : value.isBoolean() ? (Object) value.booleanValue() : value.asString());
        }
        return values;
    }

    private <T> T evaluate(Rule rule, Expression expression, Object values, Class<T> type) {
        try {
            return expression.getValue(context, values, type);
        } catch (EvaluationException | ArithmeticException e) {
            throw new SystemException(Outcome.SYSTEM_ERROR, "RULE_FAILED", "Rule " + rule.settings().code() + " cannot be applied: " + e.getMessage(), e);
        }
    }

    private Rule compile(RuleSettings rule) {
        SpelExpressionParser parser = new SpelExpressionParser();
        try {
            Rule compiled = new Rule(rule, parser.parseExpression(rule.when()), parser.parseExpression(rule.says(), BRACES), parser.parseExpression(rule.advice(), BRACES));
            List.of(compiled.when(), compiled.says(), compiled.advice()).forEach(expression -> check(rule, expression));
            return compiled;
        } catch (ParseException e) {
            throw new IllegalArgumentException("Rule " + rule.code() + " cannot be read: " + e.getMessage(), e);
        }
    }

    private void check(RuleSettings rule, Expression expression) {
        if (expression instanceof CompositeStringExpression parts) {
            List.of(parts.getExpressions()).forEach(part -> check(rule, part));
        } else if (expression instanceof SpelExpression spel) {
            check(rule, spel.getAST());
        }
    }

    private void check(RuleSettings rule, SpelNode node) {
        if (node instanceof PropertyOrFieldReference name) {
            throw new IllegalArgumentException("Rule " + rule.code() + ": write system.field instead of " + name.getName());
        }
        boolean isField = node instanceof CompoundExpression && node.getChild(0) instanceof PropertyOrFieldReference;
        if (isField) {
            String system = ((PropertyOrFieldReference) node.getChild(0)).getName();
            String field = node.getChildCount() == 2 && node.getChild(1) instanceof PropertyOrFieldReference name ? name.getName() : "";
            if (!rule.systems().contains(system)) {
                throw new IllegalArgumentException("Rule " + rule.code() + " reads " + system + ", which is not among its systems");
            }
            if (!fields.get(system).contains(field) && !CasebookSettings.BUILT_IN.contains(field)) {
                throw new IllegalArgumentException("Rule " + rule.code() + " reads " + node.toStringAST() + ", which is not a configured field");
            }
            return;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            check(rule, node.getChild(i));
        }
    }

    private static String sentence(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /** {@code #money(x)}: an amount in hundredths, such as cents or paise, as "29.99". */
    static String money(Object hundredths) {
        return hundredths == null ? "an unknown amount" : number(hundredths).movePointLeft(2).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    /** {@code #number(x)}: for systems that send numbers as text. */
    static BigDecimal number(Object value) {
        return value == null ? null : new BigDecimal(value.toString().trim());
    }
}
