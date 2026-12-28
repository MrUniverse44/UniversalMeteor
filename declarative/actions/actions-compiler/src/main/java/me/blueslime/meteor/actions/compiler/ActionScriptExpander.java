package me.blueslime.meteor.actions.compiler;

import me.blueslime.meteor.actions.api.ActionPlan;
import java.util.*;

/** Compile-time nested repeat, lexical counters and bounded expansion. No runtime parsing. */
final class ActionScriptExpander {
    private static final int MAX_DEPTH = 4, MAX_SOURCE = 1024 * 1024;
    private final ActionParser parser = new ActionParser();
    private final List<ActionSource> input;

    private record Line(
        ActionSource source,
        ActionNode node
    ) {}

    private final List<Line> parsed = new ArrayList<>();
    private final Map<Integer, Integer> pairs = new HashMap<>();
    private final List<ActionSource> output = new ArrayList<>();
    private long expandedChars;
    private int expansions;

    ActionScriptExpander(List<ActionSource> input) {
        this.input = List.copyOf(input);
    }

    List<ActionSource> expand() {
        long chars = 0;
        var stack = new ArrayDeque<Integer>();
        if (input.size() > 8192) {
            throw new IllegalArgumentException("Action source line limit");
        }
        for (var line : input) {
            chars += line.text().length();
            if (chars > MAX_SOURCE) {
                throw new ActionCompileException(line, "Action source byte/character limit");
            }
            if (line.text().isBlank() || line.text().stripLeading().startsWith("#")) {
                continue;
            }
            ActionNode node = parse(line);
            int at = parsed.size();
            parsed.add(new Line(line, node));
            if (node.type().equals("repeat")) {
                stack.push(at);
                if (stack.size() > MAX_DEPTH) {
                    throw new ActionCompileException(line, "Repeat nesting limit");
                }
            }
            if (node.type().equals("end-repeat")) {
                if (stack.isEmpty()) {
                    throw new ActionCompileException(line, "Unexpected end-repeat");
                }
                node.only();
                if (!node.payload().isBlank()) {
                    throw new ActionCompileException(line, "Unexpected end-repeat payload");
                }
                pairs.put(stack.pop(), at);
            }
        }
        if (!stack.isEmpty()) {
            throw new ActionCompileException(
                parsed.get(stack.peek()).source(),
                "Missing end-repeat"
            );
        }
        range(0, parsed.size(), Map.of());
        return List.copyOf(output);
    }

    private void range(int first, int end, Map<String, Integer> bindings) {
        for (int i = first; i < end; i++) {
            var line = parsed.get(i);
            var resolved = line.source.withText(substitute(line.source.text(), bindings));
            if (!line.node.type().equals("repeat")) {
                if (resolved.text().contains("@{")) {
                    throw new ActionCompileException(resolved, "Unbound repeat counter");
                }
                expandedChars += resolved.text().length();
                if (output.size() >= ActionPlan.MAX_STEPS || expandedChars > MAX_SOURCE) {
                    throw new ActionCompileException(resolved, "Expanded action limit");
                }
                output.add(resolved);
                continue;
            }
            var node = parse(resolved);
            try {
                node.only("variable", "var", "count", "start", "step");
                if (!node.payload().isBlank()) {
                    throw new IllegalArgumentException("Repeat payload");
                }
                String name = node.get("variable", node.get("var", "i"));
                if (!name.matches("[A-Za-z_][A-Za-z0-9_]{0,32}") || bindings.containsKey(name)) {
                    throw new IllegalArgumentException("Invalid or duplicate repeat counter");
                }
                int count = Integer.parseInt(node.required("count")),
                    start = Integer.parseInt(node.get("start", "0")),
                    step = Integer.parseInt(node.get("step", "1"));
                if (count < 1 || count > 128 || step == 0) {
                    throw new IllegalArgumentException(
                        "Repeat count 1–128 and nonzero step required"
                    );
                }
                int close = pairs.get(i);
                for (int j = 0; j < count; j++) {
                    if (++expansions > ActionPlan.MAX_STEPS * 4) {
                        throw new ActionCompileException(resolved, "Repeat iteration limit");
                    }
                    int value = Math.toIntExact((long) start + (long) j * step);
                    var nested = new HashMap<>(bindings);
                    nested.put(name, value);
                    range(i + 1, close, nested);
                }
                i = close;
            } catch (ActionCompileException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                throw new ActionCompileException(resolved, ex.getMessage(), ex);
            }
        }
    }

    private ActionNode parse(ActionSource source) {
        try {
            return parser.parse(source.text());
        } catch (RuntimeException e) {
            throw new ActionCompileException(source, e.getMessage(), e);
        }
    }

    private static String substitute(String text, Map<String, Integer> bindings) {
        for (var entry : bindings.entrySet()) {
            text = text.replace("@{" + entry.getKey() + "}", Integer.toString(entry.getValue()));
        }
        return text;
    }
}
