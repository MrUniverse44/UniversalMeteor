package me.blueslime.meteor.actions.compiler;

import me.blueslime.meteor.actions.api.*;
import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.api.Expression.*;
import me.blueslime.meteor.expressions.compiler.ExpressionCompiler;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import me.blueslime.meteor.text.compiler.TextCompiler;
import me.blueslime.meteor.text.api.Text;
import me.blueslime.meteor.placeholders.api.*;
import java.math.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.nio.file.Path;
import java.io.IOException;

/** Explicit trusted factory registry, bounded source expansion and typed prepared values. */
public final class ActionCompiler {
    private static final String SLOT = "$" + "{";
    private static final Pattern DURATION = Pattern.compile(
        "([0-9]{1,12}(?:\\.[0-9]{1,9})?)\\s*([a-zµ]+)?",
        Pattern.CASE_INSENSITIVE
    );

    @FunctionalInterface
    public interface Factory {
        ActionInstruction compile(ActionNode node, Compilation compilation);
    }

    /**
     * prepareAbsolute: capture at the corresponding source step, not the start of the entire
     * invocation.
     */
    public record Definition(
        String name,
        Set<String> aliases,
        Factory factory,
        boolean prepareAbsolute,
        boolean relativeAfter
    ) {
        public Definition {
            valid(name);
            aliases = Set.copyOf(aliases);
            aliases.forEach(ActionCompiler::valid);
            Objects.requireNonNull(factory);
        }

        public Definition(
            String name,
            Set<String> aliases,
            Factory factory,
            boolean prepareAbsolute
        ) {
            this(name, aliases, factory, prepareAbsolute, false);
        }

        public Definition(String name, Set<String> aliases, Factory factory) {
            this(name, aliases, factory, false, false);
        }
    }

    private static void valid(String name) {
        if (!Objects.requireNonNull(name).matches("[a-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("Invalid action name");
        }
    }

    public record Compilation(
        ExpressionSchema schema,
        Set<String> placeholderIds,
        PlaceholderLookup placeholders,
        ExpressionRuntime expressions
    ) {
        public Compilation {
            Objects.requireNonNull(schema);
            placeholderIds = Set.copyOf(placeholderIds);
            Objects.requireNonNull(placeholders);
            Objects.requireNonNull(expressions);
        }

        public Expression expression(String raw) {
            return new ExpressionCompiler().compile(stripExpression(raw), schema);
        }

        public Function<ActionContext, Text> text(String source) {
            for (String name : schema.variables().keySet()) {
                source = source.replace(SLOT + name + "}", SLOT + "=" + name + "}");
            }
            // Explicitly declared PAPI-style tokens only. Never parse externally supplied
            // interpolation as markup.
            for (String id : placeholderIds) {
                source = source.replace("%" + id + "%", SLOT + id + "}");
            }
            var template = new TextCompiler().compile(source, schema, placeholderIds);
            return context -> template.render(
                placeholders,
                new PlaceholderContext(
                    context.player(),
                    Optional.ofNullable(context.attributes().get("server")),
                    Optional.ofNullable(context.attributes().get("network")),
                    context.attributes()
                ),
                expressions,
                context.variables()
            );
        }

        public Function<ActionContext, Value> value(String source, Type type) {
            if (source.startsWith(SLOT)
                && source.endsWith("}")
                && (source.startsWith(SLOT + "=")
                    || schema.variables()
                        .containsKey(source.substring(2, source.length() - 1)))) {
                var expr = expression(source);
                if (expr.type() != type) {
                    throw new IllegalArgumentException("Expected " + type);
                }
                return c -> expressions.evaluate(expr, c.variables());
            }
            if (type == Type.STRING) {
                var template = text(source);
                return c -> Value.of(template.apply(c).plain());
            }
            // A declared placeholder may provide one numeric value. It is validated, not evaluated
            // as arbitrary code.
            if (type == Type.NUMBER
                && placeholderIds.stream()
                    .anyMatch(
                        id -> source.equals("%" + id + "%")
                            || source.equals(SLOT + id + "}")
                    )) {
                var render = text(source);
                return c -> Value.of(new BigDecimal(render.apply(c).plain()));
            }
            var expr = expression(source);
            if (expr.type() != type) {
                throw new IllegalArgumentException("Expected " + type);
            }
            return c -> expressions.evaluate(expr, c.variables());
        }

        public ActionPlan.Delay delay(String input) {
            if (input.startsWith(SLOT + "=") && input.endsWith("}")) {
                var expr = expression(input);
                if (expr.type() != Type.NUMBER) {
                    throw new IllegalArgumentException("Numeric milliseconds required");
                }
                return c -> duration(expressions.evaluate(expr, c.variables()).number(), "ms");
            }
            if (input.contains(SLOT)
                || placeholderIds.stream().anyMatch(id -> input.contains("%" + id + "%"))) {
                var render = text(input);
                return c -> parseDuration(render.apply(c).plain());
            }
            Duration d = parseDuration(input);
            return c -> d;
        }
    }

    private static String stripExpression(String raw) {
        if (raw.startsWith(SLOT) && raw.endsWith("}")) {
            return raw.substring(raw.startsWith(SLOT + "=") ? 3 : 2, raw.length() - 1);
        }
        return raw;
    }

    public static Duration parseDuration(String input) {
        var matcher = DURATION.matcher(Objects.requireNonNull(input).strip());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Invalid duration: " + input);
        }
        return duration(
            new BigDecimal(matcher.group(1)),
            Objects.requireNonNullElse(matcher.group(2), "ms")
        );
    }

    private static Duration duration(BigDecimal n, String unit) {
        if (n.signum() < 0) {
            throw new IllegalArgumentException("Negative delay");
        }
        long nanosPer = switch (unit.toLowerCase(Locale.ROOT)) {
        case "ns" -> 1;
        case "us", "µs" -> 1000;
        case "ms" -> 1_000_000;
        case "s", "sec", "secs", "second", "seconds" -> 1_000_000_000;
        case "m", "min", "mins", "minute", "minutes" -> 60_000_000_000L;
        case "t", "tick", "ticks" -> 50_000_000;
        case "h", "hour", "hours" -> 3_600_000_000_000L;
        default -> throw new IllegalArgumentException("Unknown duration unit: " + unit);
        };
        var ns = n.multiply(BigDecimal.valueOf(nanosPer));
        if (ns.compareTo(BigDecimal.valueOf(Duration.ofMinutes(10).toNanos())) > 0) {
            throw new IllegalArgumentException("Delay limit");
        }
        return Duration.ofNanos(ns.setScale(0, RoundingMode.HALF_UP).longValueExact());
    }

    private final Map<String, Definition> definitions;

    public ActionCompiler(Collection<Definition> custom) {
        var copy = new HashMap<String, Definition>();
        var all = new ArrayList<>(builtins());
        all.addAll(custom);
        for (var def : all) {
            for (var name : concat(def.name(), def.aliases())) {
                if (copy.putIfAbsent(name, def) != null) {
                    throw new IllegalArgumentException("Duplicate action " + name);
                }
            }
        }
        definitions = Map.copyOf(copy);
    }

    private static List<String> concat(String n, Set<String> a) {
        var l = new ArrayList<String>();
        l.add(n);
        l.addAll(a);
        return l;
    }

    /**
     * Compiles the action file and its permitted source references into an executable plan.
     */
    public ActionPlan compile(Path path, Compilation c) throws IOException {
        return compileSources(ActionScriptLoader.load(path), c);
    }

    /**
     * Compiles inline action syntax using the supplied compilation context.
     */
    public ActionPlan compileInline(String text, Compilation c) {
        return compile(new ActionParser().splitInline(text), c);
    }

    public ActionPlan compile(List<String> lines, Compilation c) {
        if (lines.size() > 8192) {
            throw new IllegalArgumentException("Action source line limit");
        }
        var source = new ArrayList<ActionSource>();
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i) != null) {
                source.add(new ActionSource("<memory>", i + 1, lines.get(i)));
            }
        }
        return compileSources(source, c);
    }

    /**
     * Compiles the supplied detached action sources into a validated plan.
     */
    public ActionPlan compileSources(List<ActionSource> source, Compilation c) {
        Objects.requireNonNull(c);
        var parser = new ActionParser();
        var steps = new ArrayList<ActionPlan.Step>();
        for (var line : new ActionScriptExpander(source).expand()) {
            try {
                var parsed = parser.parse(line.text());
                var def = definitions.get(parsed.type());
                if (def == null) {
                    throw new IllegalArgumentException("Unknown action " + parsed.type());
                }
                var attrs = new HashMap<>(parsed.attributes());
                String at = attrs.remove("at"),
                    after = attrs.remove("after"),
                    condition = attrs.remove("if"),
                    await = attrs.remove("await"),
                    awaitAt = attrs.remove("await-at");
                if (awaitAt != null) {
                    if (at != null) {
                        throw new IllegalArgumentException(
                            "at and await-at are mutually exclusive"
                        );
                    }
                    at = awaitAt;
                    await = "true";
                }
                if (at != null && after != null) {
                    throw new IllegalArgumentException("at and after are mutually exclusive");
                }
                boolean waits = await != null && booleanValue(await);
                if (await != null && at == null) {
                    throw new IllegalArgumentException("await requires at");
                }
                var guard = Optional.ofNullable(condition).map(c::expression);
                ActionPlan.Timing timing;
                if (def.name().equals("join")) {
                    if (at != null || after != null || condition != null) {
                        throw new IllegalArgumentException(
                            "join is an unconditional timeline barrier"
                        );
                    }
                    timing = new ActionPlan.Barrier();
                } else {
                    timing = at != null
                        ? new ActionPlan.At(c.delay(at), waits)
                        : after != null
                            ? (def.relativeAfter()
                                ? new ActionPlan.At(c.delay(after), false, true)
                                : new ActionPlan.After(c.delay(after)))
                            : new ActionPlan.Immediate();
                }
                var node = new ActionNode(def.name(), attrs, parsed.payload());
                steps.add(
                    new ActionPlan.Step(
                        def.name(),
                        def.factory().compile(node, c),
                        guard,
                        timing,
                        def.prepareAbsolute()
                            && timing instanceof ActionPlan.At
                            && guard.isEmpty()
                    )
                );
            } catch (ActionCompileException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new ActionCompileException(line, e.getMessage(), e);
            }
        }
        return new ActionPlan(steps);
    }

    private static boolean booleanValue(String value) {
        if (value.equalsIgnoreCase("true")) {
            return true;
        }
        if (value.equalsIgnoreCase("false")) {
            return false;
        }
        throw new IllegalArgumentException("Invalid boolean: " + value);
    }

    private static List<Definition> builtins() {
        return List.of(
            new Definition(
                "set-temp-variable",
                Set.of("set-variable", "temp-variable"),
                (n, c) -> {
                    n.only("name", "id", "value", "numeric", "math", "type");
                    String key = n.get("name", n.get("id", ""));
                    var type = c.schema().variables().get(key);
                    if (type == null) {
                        throw new IllegalArgumentException(
                            "Variable absent from schema: " + key
                        );
                    }
                    if ((booleanValue(n.get("numeric", "false"))
                        || booleanValue(n.get("math", "false")))
                        && type != Type.NUMBER) {
                        throw new IllegalArgumentException(
                            "Numeric flag requires NUMBER variable"
                        );
                    }
                    if (n.attributes().containsKey("type")
                        && Type.valueOf(n.required("type").toUpperCase(Locale.ROOT)) != type) {
                        throw new IllegalArgumentException(
                            "Configured type differs from schema"
                        );
                    }
                    var value = c.value(n.get("value", n.payload()), type);
                    return ctx -> () -> {
                        ctx.set(key, value.apply(ctx));
                        return CompletableFuture.completedFuture(
                            ActionInstruction.Result.CONTINUE
                        );
                    };
                }
            ),
            new Definition(
                "clear-temp-variable",
                Set.of("clear-variable", "unset-variable"),
                (n, c) -> {
                    n.only("name", "id");
                    String key = n.get("name", n.get("id", n.payload())).strip();
                    if (!c.schema().variables().containsKey(key)) {
                        throw new IllegalArgumentException("Unknown variable " + key);
                    }
                    return ctx -> () -> {
                        ctx.clear(key);
                        return CompletableFuture.completedFuture(
                            ActionInstruction.Result.CONTINUE
                        );
                    };
                }
            ),
            new Definition(
                "stop",
                Set.of(),
                (n, c) -> {
                    n.only();
                    if (!n.payload().isBlank()) {
                        throw new IllegalArgumentException("stop payload");
                    }
                    return ctx -> () -> CompletableFuture.completedFuture(
                        ActionInstruction.Result.STOP
                    );
                }
            ),
            new Definition(
                "noop",
                Set.of("wait"),
                (n, c) -> {
                    n.only();
                    if (!n.payload().isBlank()) {
                        throw new IllegalArgumentException("Use after= for delay");
                    }
                    return ctx -> () -> CompletableFuture.completedFuture(
                        ActionInstruction.Result.CONTINUE
                    );
                }
            ),
            new Definition(
                "join",
                Set.of("await-timeline"),
                (n, c) -> {
                    n.only();
                    if (!n.payload().isBlank()) {
                        throw new IllegalArgumentException("join payload");
                    }
                    return ctx -> () -> CompletableFuture.completedFuture(
                        ActionInstruction.Result.CONTINUE
                    );
                }
            )
        );
    }
}
