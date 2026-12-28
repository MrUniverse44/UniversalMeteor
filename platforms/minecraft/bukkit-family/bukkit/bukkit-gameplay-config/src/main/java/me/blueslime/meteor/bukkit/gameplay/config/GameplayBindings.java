package me.blueslime.meteor.bukkit.gameplay.config;

import me.blueslime.meteor.actions.api.*;
import me.blueslime.meteor.actions.compiler.*;
import me.blueslime.meteor.bukkit.conditions.BukkitConditions;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.text.api.Text;
import java.util.*;
import java.util.function.*;

/** Reusable, host-supplied compiler binding. Compiles once at configuration publication. */
public record GameplayBindings(
    String namespace,
    ActionCompiler actions,
    ActionCompiler.Compilation compilation,
    Function<String, Predicate<ActionContext>> extraConditions
) {
    public GameplayBindings {
        NamespacedKey.parse(namespace + ":validation");
        Objects.requireNonNull(actions);
        Objects.requireNonNull(compilation);
        Objects.requireNonNull(extraConditions);
    }

    public GameplayBindings(
        String namespace,
        ActionCompiler actions,
        ActionCompiler.Compilation compilation
    ) {
        this(
            namespace,
            actions,
            compilation,
            condition -> {
                throw new IllegalArgumentException(
                    "Unsupported legacy condition: " + condition
                );
            }
        );
    }

    public NamespacedKey id(String id) {
        return NamespacedKey.parse(
            id.contains(":") ? id : namespace + ":" + id.toLowerCase(Locale.ROOT)
        );
    }

    Function<ActionContext, Text> text(String source) {
        var matcher = java.util.regex.Pattern.compile("%([A-Za-z0-9_.:-]{1,128})%").matcher(source);
        while (matcher.find()) {
            if (!compilation.placeholderIds().contains(matcher.group(1))) {
                throw new IllegalArgumentException("Undeclared placeholder " + matcher.group());
            }
        }
        return compilation.text(source);
    }

    ActionPlan plan(List<String> lines) {
        return actions.compile(lines, compilation);
    }

    Predicate<ActionContext> conditions(List<String> lines, String mode) {
        boolean any = switch (mode.toLowerCase(Locale.ROOT)) {
        case "all", "and" -> false;
        case "any", "one", "or" -> true;
        default -> throw new IllegalArgumentException("Unknown condition mode " + mode);
        };
        if (lines.isEmpty()) {
            return c -> true;
        }
        var predicates = lines.stream().map(this::condition).toList();
        return any ? BukkitConditions.any(predicates) : BukkitConditions.all(predicates);
    }

    private Predicate<ActionContext> condition(String source) {
        var stripped = source.strip();
        boolean negated = stripped.startsWith("!");
        if (negated) {
            stripped = stripped.substring(1).strip();
        }
        // Legacy syntax follows ConditionParser's []/<> header and type:payload forms.
        ActionNode node = new ActionParser().parse(stripped);
        Predicate<ActionContext> predicate = switch (node.type()) {
        case "permission", "perm" -> {
            node.only("permission", "value");
            String key = node.get("permission", node.get("value", node.payload()));
            if (key.isBlank()) {
                throw new IllegalArgumentException("Missing permission");
            }
            yield BukkitConditions.permission(key);
        }
        case "exists" -> {
            node.only("key", "variable");
            String variable = node.get("variable", "");
            if (!variable.isBlank()) {
                yield BukkitConditions.exists(variable);
            }
            String key = node.get("key", node.payload());
            if (key.isBlank()) {
                throw new IllegalArgumentException("Missing context key");
            }
            yield c -> c.attributes().containsKey(key);
        }
        case "context", "placeholder", "papi" -> comparison(node);
        case "expression", "expr" -> {
            node.only("value");
            yield BukkitConditions.expression(
                node.get("value", node.payload()),
                compilation
            );
        }
        default ->
            Objects.requireNonNull(
                extraConditions.apply(stripped),
                "Unbound legacy condition"
            );
        };
        return negated ? predicate.negate() : predicate;
    }

    private Predicate<ActionContext> comparison(ActionNode node) {
        boolean context = node.type().equals("context");
        if (context) {
            node.only("key", "operator", "value", "right", "source");
        } else {
            node.only("left", "operator", "right", "value");
        }
        String left = node.get(context ? "key" : "left", ""),
            operator = node.get("operator", ""),
            right = node.get("right", node.get("value", ""));
        if (left.isEmpty() || operator.isEmpty() || right.isEmpty()) {
            var split = splitComparison(node.payload());
            left = split.get(0);
            operator = split.get(1);
            right = split.get(2);
        }
        var op = operator(operator);
        var expected = text(right);
        Function<ActionContext, String> actual;
        if (context) {
            String key = left;
            String source = node.get("source", "auto").toLowerCase(Locale.ROOT);
            actual = switch (source) {
            case "variable", "variables" ->
                c -> {
                    var v = c.variables().get(key);
                    return v == null ? null : v.display();
                };
            case "context", "value", "values" -> c -> c.attributes().get(key);
            case "auto" ->
                c -> {
                    var v = c.variables().get(key);
                    return v == null ? c.attributes().get(key) : v.display();
                };
            default ->
                throw new IllegalArgumentException(
                    "Unknown context source " + source
                );
            };
        } else {
            var rendered = text(left);
            actual = c -> rendered.apply(c).plain();
        }
        return c -> {
            String value = actual.apply(c);
            return value != null && op.test(value, expected.apply(c).plain());
        };
    }

    private static List<String> splitComparison(String source) {
        String[] operators = { "!*=", "=i=", ">=", "<=", "!=", "==", "|-", "-|", "*=", ">", "<" };
        char quote = 0;
        boolean escaped = false;
        for (int i = 0; i < source.length(); i++) {
            char ch = source.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (ch == '\\') {
                escaped = true;
                continue;
            }
            if (quote != 0) {
                if (ch == quote) {
                    quote = 0;
                }
                continue;
            }
            if (ch == '"' || ch == '\'') {
                quote = ch;
                continue;
            }
            for (String token : operators) {
                if (source.startsWith(token, i)) {
                    String left = unquote(source.substring(0, i).strip()),
                        right = unquote(source.substring(i + token.length()).strip());
                    if (left.isEmpty() || right.isEmpty()) {
                        throw new IllegalArgumentException("Missing comparison operand");
                    }
                    return List.of(left, token, right);
                }
            }
        }
        throw new IllegalArgumentException("Missing comparison operator");
    }

    private static String unquote(String s) {
        if (s.length() >= 2
            && ((s.startsWith("\"") && s.endsWith("\""))
                || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static BiPredicate<String, String> operator(String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
        case "==", "equals" -> (a, b) -> compare(a, b) == 0;
        case "!=", "not-equals", "!*=" -> (a, b) -> compare(a, b) != 0;
        case ">" -> (a, b) -> compare(a, b) > 0;
        case ">=" -> (a, b) -> compare(a, b) >= 0;
        case "<" -> (a, b) -> compare(a, b) < 0;
        case "<=" -> (a, b) -> compare(a, b) <= 0;
        case "=i=" -> String::equalsIgnoreCase;
        case "|-", "starts-with" -> String::startsWith;
        case "-|", "ends-with" -> String::endsWith;
        case "*=", "contains" -> String::contains;
        case "not-contains" -> (a, b) -> !a.contains(b);
        default -> throw new IllegalArgumentException("Unknown comparison operator " + raw);
        };
    }

    private static int compare(String a, String b) {
        try {
            return new java.math.BigDecimal(a.strip())
                .compareTo(new java.math.BigDecimal(b.strip()));
        } catch (NumberFormatException ignored) {
            return a.compareTo(b);
        }
    }
}
