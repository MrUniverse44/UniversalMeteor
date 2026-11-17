package me.blueslime.meteor.paper.extras.actions.compiler;

import me.blueslime.meteor.paper.extras.actions.api.Action;
import me.blueslime.meteor.paper.extras.actions.api.ActionInstruction;

import me.blueslime.meteor.paper.extras.actions.compiler.decorator.ActionInstructionDecorators;
import me.blueslime.meteor.paper.extras.actions.compiler.decorator.AfterActionDecorator;
import me.blueslime.meteor.paper.extras.actions.compiler.decorator.AtActionDecorator;
import me.blueslime.meteor.paper.extras.actions.list.packet.PacketEntityService;

import me.blueslime.meteor.paper.extras.actions.exception.ActionCompileException;

import me.blueslime.meteor.paper.extras.actions.registry.ActionRegistry;

import me.blueslime.meteor.paper.extras.actions.runtime.ActionPlan;
import me.blueslime.meteor.paper.extras.actions.runtime.CompiledAction;

import me.blueslime.meteor.paper.extras.runtime.value.RuntimeValueCompiler;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.HashSet;
import java.util.Set;
import me.blueslime.meteor.paper.extras.runtime.RuntimeValue;

public final class ActionCompiler {

    private final ActionRegistry registry;

    private final ActionParser parser;

    private final RuntimeValueCompiler values;

    private final ActionCompileContext compileContext;

    private final ActionInstructionDecorators decorators;
    private final AtActionDecorator atDecorator;

    /** Source-compatible constructor for consumers that do not use at=. */
    public ActionCompiler(ActionRegistry registry, ActionParser parser, RuntimeValueCompiler values) {
        this(registry, parser, values, null);
    }

    public ActionCompiler(
            ActionRegistry registry,
            ActionParser parser,
            RuntimeValueCompiler values,
            PacketEntityService packetEntities
    ) {
        this.registry =
                Objects.requireNonNull(
                        registry,
                        "registry"
                );

        this.parser =
                Objects.requireNonNull(
                        parser,
                        "parser"
                );

        this.values =
                Objects.requireNonNull(
                        values,
                        "values"
                );

        this.compileContext =
                new ActionCompileContext(
                        this,
                        values
                );

        this.atDecorator = new AtActionDecorator(packetEntities, values);
        this.decorators =
                new ActionInstructionDecorators(
                        List.of(
                                new AfterActionDecorator(
                                        values
                                )
                        )
                );
    }

    public ActionPlan compile(
            Collection<String> source
    ) {
        if (
                source == null ||
                        source.isEmpty()
        ) {
            return ActionPlan.EMPTY;
        }

        // Expand declarative loops ONCE, before creating the immutable plan.
        // No loop counters, template expansion or parsing on animation ticks.
        List<String> expanded = expandRepeats(new ArrayList<>(source), java.util.Map.of(), 0);
        List<CompiledAction> compiled = new ArrayList<>(expanded.size());
        Set<String> staticSkulls = new HashSet<>();
        List<RuntimeValue<String>> dynamicSkulls = new ArrayList<>();

        int index =
                0;

        for (String raw : expanded) {
            if (
                    raw == null ||
                            raw.isBlank()
            ) {
                index++;
                continue;
            }

            try {
                compiled.add(compileRaw(raw));
                collectSkullResources(parser.parse(raw), staticSkulls, dynamicSkulls);

            } catch (
                    ActionCompileException exception
            ) {
                throw new ActionCompileException(
                        "Unable to compile action #"
                                + index
                                + " ('"
                                + raw
                                + "'): "
                                + exception.getMessage(),
                        exception
                );

            } catch (
                    RuntimeException exception
            ) {
                throw new ActionCompileException(
                        "Unable to compile action #"
                                + index
                                + " ('"
                                + raw
                                + "')",
                        exception
                );
            }

            index++;
        }

        if (compiled.isEmpty()) {
            return ActionPlan.EMPTY;
        }

        return new ActionPlan(compiled, staticSkulls, dynamicSkulls);
    }

    private static final int MAX_EXPANDED_ACTIONS = 4096;
    private static final int MAX_REPEAT_DEPTH = 4;

    /**
     * Compile-time syntax:
     * <repeat variable="i" count="40"> ... @{i} ... <end-repeat>
     * Supports nesting. All input is expanded into a bounded immutable plan.
     */
    private List<String> expandRepeats(List<String> source, java.util.Map<String, Integer> bindings, int depth) {
        if (depth > MAX_REPEAT_DEPTH) throw new ActionCompileException("Repeat nesting exceeds " + MAX_REPEAT_DEPTH);
        List<String> result = new ArrayList<>();
        for (int i = 0; i < source.size(); i++) {
            String raw = source.get(i);
            if (raw == null || raw.isBlank() || raw.strip().startsWith("#")) continue;
            String substituted = substitute(raw, bindings);
            ActionNode node = parser.parse(substituted);
            if (node.type().equals("end-repeat")) {
                throw new ActionCompileException("Unexpected <end-repeat>");
            }
            if (!node.type().equals("repeat")) {
                result.add(substituted);
            } else {
                String variable = node.attribute("variable", node.attribute("var", "i"));
                if (!variable.matches("[A-Za-z_][A-Za-z0-9_]{0,32}") || bindings.containsKey(variable))
                    throw new ActionCompileException("Invalid or duplicate repeat variable: " + variable);
                int count = node.intAttribute("count", -1);
                int start = node.intAttribute("start", 0);
                int step = node.intAttribute("step", 1);
                if (count < 1 || count > 128 || step == 0)
                    throw new ActionCompileException("repeat requires count=1..128 and nonzero step");
                int nesting = 1, close = -1;
                for (int j = i + 1; j < source.size(); j++) {
                    String candidate = source.get(j);
                    if (candidate == null || candidate.isBlank() || candidate.strip().startsWith("#")) continue;
                    String kind = parser.parse(substitute(candidate, bindings)).type();
                    if (kind.equals("repeat")) nesting++;
                    if (kind.equals("end-repeat") && --nesting == 0) { close = j; break; }
                    if (!kind.equals("end-repeat")) { /* unchanged nesting */ }
                }
                if (close == -1) throw new ActionCompileException("Missing <end-repeat> for " + variable);
                List<String> body = source.subList(i + 1, close);
                for (int n = 0; n < count; n++) {
                    long value = (long) start + (long) n * step;
                    if (value > Integer.MAX_VALUE || value < Integer.MIN_VALUE)
                        throw new ActionCompileException("repeat counter overflow");
                    java.util.Map<String, Integer> env = new java.util.HashMap<>(bindings);
                    env.put(variable, (int) value);
                    result.addAll(expandRepeats(body, env, depth + 1));
                    if (result.size() > MAX_EXPANDED_ACTIONS)
                        throw new ActionCompileException("Expanded ActionPlan exceeds " + MAX_EXPANDED_ACTIONS + " steps");
                }
                i = close;
            }
            if (result.size() > MAX_EXPANDED_ACTIONS)
                throw new ActionCompileException("Expanded ActionPlan exceeds " + MAX_EXPANDED_ACTIONS + " steps");
        }
        return result;
    }

    private static String substitute(String input, java.util.Map<String, Integer> bindings) {
        String result = input;
        for (var entry : bindings.entrySet()) {
            result = result.replace("@{" + entry.getKey() + "}", Integer.toString(entry.getValue()));
        }
        return result;
    }

    public ActionPlan compile(
            String raw
    ) {
        if (
                raw == null ||
                        raw.isBlank()
        ) {
            return ActionPlan.EMPTY;
        }

        // The single-action path must collect resources as well.
        return compile(List.of(raw));
    }

    public ActionPlan compileInline(
            String input
    ) {
        try {
            return compile(
                    parser.splitInline(
                            input
                    )
            );

        } catch (
                ActionCompileException exception
        ) {
            throw exception;

        } catch (
                RuntimeException exception
        ) {
            throw new ActionCompileException(
                    "Unable to compile inline actions: "
                            + input,
                    exception
            );
        }
    }

    private CompiledAction compileRaw(
            String raw
    ) {
        ActionNode node;

        try {
            node =
                    parser.parse(
                            raw
                    );

        } catch (
                RuntimeException exception
        ) {
            throw new ActionCompileException(
                    "Unable to parse action '"
                            + raw
                            + "'",
                    exception
            );
        }

        return compileNode(
                node
        );
    }

    private CompiledAction compileNode(
            ActionNode node
    ) {
        Action action =
                registry
                        .find(
                                node.type()
                        )
                        .orElseThrow(
                                () ->
                                        new ActionCompileException(
                                                "Unknown action '"
                                                        + node.type()
                                                        + "' in: "
                                                        + node.raw()
                                        )
                        );

        try {
            ActionInstruction instruction =
                    Objects.requireNonNull(
                            action.compile(
                                    node,
                                    compileContext
                            ),
                            "Compiled ActionInstruction"
                    );

            if (action.handlesAfterAttribute()) {
                // Packet set/destroy actions capture their parameters BEFORE
                // scheduling. Their at= and after= are both absolute offsets.
            } else if (node.attribute("at") != null) {
                instruction = atDecorator.decorate(node, instruction);
            } else {
                instruction = decorators.decorate(node, instruction);
            }

            return new CompiledAction(
                    action.id(),
                    action.requirements(
                            node
                    ),
                    instruction
            );

        } catch (
                ActionCompileException exception
        ) {
            throw exception;

        } catch (
                RuntimeException exception
        ) {
            throw new ActionCompileException(
                    "Unable to compile action '"
                            + node.raw()
                            + "'",
                    exception
            );
        }
    }

    /** Collect declared skull resources once, after compile-time repeat expansion.
     * A dynamic skull is resolved once per invocation, before any Actions run.
     */
    private void collectSkullResources(ActionNode node, Set<String> staticSkulls,
                                       List<RuntimeValue<String>> dynamicSkulls) {
        String type = node.type();
        if (!type.equals("set-packet-entity") && !type.equals("set-packet-entity-skull")
                && !type.equals("set-packet-entity-attribute")) return;
        String raw = node.attribute("skull");
        if (raw == null && type.equals("set-packet-entity-skull")) raw = node.attribute("value");
        if (raw == null && "skull".equalsIgnoreCase(node.attribute("attribute"))) raw = node.attribute("value");
        if (raw == null || raw.isBlank()) return;
        if (raw.equals("true") && node.attribute("value") != null) raw = node.attribute("value");
        if (raw.contains("${") || raw.contains("%") || raw.contains("<")) {
            dynamicSkulls.add(values.compileString(raw));
        } else {
            staticSkulls.add(raw);
        }
    }

    public RuntimeValueCompiler values() {
        return values;
    }
}