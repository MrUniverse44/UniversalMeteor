package me.blueslime.meteor.commands.brigadier;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.arguments.*;
import com.mojang.brigadier.builder.*;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.suggestion.*;
import com.mojang.brigadier.tree.LiteralCommandNode;
import me.blueslime.meteor.commands.api.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/**
 * Materializes the detached Meteor tree into vanilla Brigadier argument codecs. A stale native node
 * captures only a scalar route generation, never an extension handler. Native syntax
 * validation/hints are followed by one neutral runtime invocation. Native numeric bounds and quoted
 * syntax are serialized by the platform's own Brigadier.
 */
public final class BrigadierTree {
    private BrigadierTree() {}

    public interface Bridge<S> {
        CommandSource source(S nativeSource);

        CommandService commands();

        void reply(
            S nativeSource,
            CommandSource invocation,
            java.util.concurrent.CompletionStage<CommandResult> result
        );
    }

    public static <S> LiteralCommandNode<S> build(
        CommandRoute route,
        String nativeLabel,
        Bridge<S> bridge
    ) {
        Objects.requireNonNull(route);
        Objects.requireNonNull(nativeLabel);
        Objects.requireNonNull(bridge);
        return literal(route, route.tree(), nativeLabel, bridge).build();
    }

    private static <S> LiteralArgumentBuilder<S> literal(
        CommandRoute route,
        CommandTree tree,
        String label,
        Bridge<S> bridge
    ) {
        var root = LiteralArgumentBuilder.<S>literal(label)
            .requires(s -> visible(route, tree, bridge, s));
        for (var child : tree.children()) {
            var canonical = literal(route, child, child.literal(), bridge).build();
            root.then(canonical);
            // Redirect aliases to one canonical subtree. Avoids combinatorial duplication.
            for (var alias : child.aliases()) {
                var alternative = LiteralArgumentBuilder.<S>literal(alias)
                    .requires(s -> visible(route, child, bridge, s));
                if (canonical.getCommand() != null) {
                    alternative.executes(canonical.getCommand());
                }
                root.then(alternative.redirect(canonical));
            }
        }
        tree.endpoint()
            .ifPresent(
                endpoint -> {
                    var fields = endpoint.fields();
                    if (fields.isEmpty() || !fields.getFirst().required()) {
                        root.executes(executor(route, bridge));
                    }
                    if (!fields.isEmpty()) {
                        var occupied = new HashSet<String>();
                        tree.children().forEach(c -> occupied.addAll(c.labels()));
                        root.then(argument(route, fields, 0, occupied, bridge));
                    }
                }
            );
        return root;
    }

    private static <S> boolean visible(
        CommandRoute route,
        CommandTree tree,
        Bridge<S> bridge,
        S nativeSource
    ) {
        try {
            return bridge.commands().isCurrent(route.token())
                && tree.allows(bridge.source(nativeSource));
        } catch (RuntimeException ex) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static <S> RequiredArgumentBuilder<S, Object> argument(
        CommandRoute route,
        List<CommandTree.Field> fields,
        int index,
        Set<String> occupied,
        Bridge<S> bridge
    ) {
        var field = fields.get(index);
        String wireName = field.name();
        while (occupied.contains(wireName)) {
            wireName += "_arg";
        }
        var builder = RequiredArgumentBuilder.<S, Object>argument(
            wireName,
            (com.mojang.brigadier.arguments.ArgumentType<Object>) wire(field)
        );
        builder.suggests(
            (context, request) -> suggest(route, bridge, context.getSource(), request)
        );
        if (index == fields.size() - 1 || !fields.get(index + 1).required()) {
            builder.executes(executor(route, bridge));
        }
        if (index + 1 < fields.size()) {
            builder.then(argument(route, fields, index + 1, Set.of(), bridge));
        }
        return builder;
    }

    private static com.mojang.brigadier.arguments.ArgumentType<?> wire(CommandTree.Field field) {
        if (field.mode() == me.blueslime.meteor.commands.api.Argument.Mode.GREEDY) {
            return StringArgumentType.greedyString();
        }
        return switch (field.syntax()) {
        case ArgumentSyntax.Word ignored -> StringArgumentType.word();
        case ArgumentSyntax.StringValue ignored -> StringArgumentType.string();
        case ArgumentSyntax.Bool ignored -> BoolArgumentType.bool();
        case ArgumentSyntax.IntRange(var min, var max) -> IntegerArgumentType.integer(min, max);
        case ArgumentSyntax.LongRange(var min, var max) -> LongArgumentType.longArg(min, max);
        case ArgumentSyntax.FloatRange(var min, var max) ->
            FloatArgumentType.floatArg(min, max);
        case ArgumentSyntax.DoubleRange(var min, var max) ->
            DoubleArgumentType.doubleArg(min, max);
        };
    }

    private static <S> Command<S> executor(CommandRoute route, Bridge<S> bridge) {
        return context -> {
            var normalized = canonical(route, context.getInput());
            var source = bridge.source(context.getSource());
            bridge.reply(
                context.getSource(),
                source,
                bridge.commands().dispatch(route.token(), source, normalized.text())
            );
            // Command handlers may complete asynchronously. This only reports accepted invocation.
            return Command.SINGLE_SUCCESS;
        };
    }

    private static <S> CompletableFuture<Suggestions> suggest(
        CommandRoute route,
        Bridge<S> bridge,
        S source,
        SuggestionsBuilder request
    ) {
        var input = request.getInput();
        var normalized = canonical(route, input);
        return completed(
            input,
            normalized.offset(),
            bridge.commands().suggest(route.token(), bridge.source(source), normalized.text())
        );
    }

    /**
     * Display-only tree for Commodore. Bukkit remains the execution/suggestions authority. A
     * root-level visibility predicate is not enough to advertise more restrictive child routes, so
     * omit them (text completion can still expose them to an authorized sender). Dummy Brigadier
     * executors only mark complete syntax.
     */
    public static LiteralCommandNode<Object> hints(CommandRoute route) {
        var tree = route.tree();
        return hintLiteral(tree, tree.literal(), Set.copyOf(tree.permissions()), tree.sources())
            .build();
    }

    private static LiteralArgumentBuilder<Object> hintLiteral(
        CommandTree tree,
        String label,
        Set<String> rootPermissions,
        Set<CommandSource.Kind> rootSources
    ) {
        var root = LiteralArgumentBuilder.<Object>literal(label);
        for (var child : tree.children()) {
            if (!rootPermissions.containsAll(child.permissions())
                || !child.sources().containsAll(rootSources)) {
                continue;
            }
            var canonical = hintLiteral(child, child.literal(), rootPermissions, rootSources).build();
            root.then(canonical);
            for (var alias : child.aliases()) {
                var redirect = LiteralArgumentBuilder.<Object>literal(alias);
                if (canonical.getCommand() != null) {
                    redirect.executes(c -> Command.SINGLE_SUCCESS);
                }
                root.then(redirect.redirect(canonical));
            }
        }
        tree.endpoint()
            .ifPresent(
                endpoint -> {
                    var fields = endpoint.fields();
                    if (fields.isEmpty() || !fields.getFirst().required()) {
                        root.executes(c -> Command.SINGLE_SUCCESS);
                    }
                    if (!fields.isEmpty()) {
                        var occupied = new HashSet<String>();
                        tree.children().forEach(c -> occupied.addAll(c.labels()));
                        root.then(hintArgument(fields, 0, occupied));
                    }
                }
            );
        return root;
    }

    @SuppressWarnings("unchecked")
    private static RequiredArgumentBuilder<Object, Object> hintArgument(
        List<CommandTree.Field> fields,
        int index,
        Set<String> occupied
    ) {
        var field = fields.get(index);
        String name = field.name();
        while (occupied.contains(name)) {
            name += "_arg";
        }
        var arg = RequiredArgumentBuilder.<Object, Object>argument(
            name,
            (com.mojang.brigadier.arguments.ArgumentType<Object>) wire(field)
        );
        if (index == fields.size() - 1 || !fields.get(index + 1).required()) {
            arg.executes(c -> Command.SINGLE_SUCCESS);
        }
        if (index + 1 < fields.size()) {
            arg.then(hintArgument(fields, index + 1, Set.of()));
        }
        return arg;
    }

    /**
     * A stable command gateway for hosts that cannot add/remove new native roots outside a
     * lifecycle event.
     */
    public static <S> LiteralCommandNode<S> gateway(String label, Bridge<S> bridge) {
        var root = LiteralArgumentBuilder.<S>literal(label)
            .requires(
                source -> {
                    try {
                        return bridge.source(source).isCurrent();
                    } catch (RuntimeException ex) {
                        return false;
                    }
                }
            );
        var arguments = RequiredArgumentBuilder.<S, String>argument(
            "command",
            StringArgumentType.greedyString()
        );
        arguments
            .suggests(
                (context, request) -> {
                    var raw = request.getInput();
                    int start = tailStart(raw);
                    return completed(
                        raw,
                        start,
                        bridge.commands()
                            .suggest(
                                bridge.source(context.getSource()),
                                raw.substring(start)
                            )
                    );
                }
            )
            .executes(
                context -> {
                    var raw = context.getInput();
                    int start = tailStart(raw);
                    var source = bridge.source(context.getSource());
                    bridge.reply(
                        context.getSource(),
                        source,
                        bridge.commands().dispatch(source, raw.substring(start))
                    );
                    return Command.SINGLE_SUCCESS;
                }
            );
        root.then(arguments)
            .executes(
                ctx -> {
                    bridge.reply(
                        ctx.getSource(),
                        bridge.source(ctx.getSource()),
                        CompletableFuture.completedStage(
                            CommandResult.success(
                                "Usage: /" + label + " <Meteor command>"
                            )
                        )
                    );
                    return Command.SINGLE_SUCCESS;
                }
            );
        return root.build();
    }

    private record Input(
        String text,
        int offset
    ) {}

    private static Input canonical(CommandRoute route, String raw) {
        int end = rootEnd(raw);
        String id = route.id().toString();
        return new Input(id + raw.substring(end), end - id.length());
    }

    private static int rootEnd(String raw) {
        int index = 0;
        while (index < raw.length() && Character.isWhitespace(raw.charAt(index))) {
            index++;
        }
        if (index < raw.length() && raw.charAt(index) == '/') {
            index++;
        }
        while (index < raw.length() && !Character.isWhitespace(raw.charAt(index))) {
            index++;
        }
        return index;
    }

    private static int tailStart(String raw) {
        int index = rootEnd(raw);
        while (index < raw.length() && Character.isWhitespace(raw.charAt(index))) {
            index++;
        }
        return index;
    }

    private static CompletableFuture<Suggestions> completed(
        String raw,
        int offset,
        List<CommandSuggestion> neutral
    ) {
        var suggestions = new ArrayList<Suggestion>();
        for (var candidate : neutral) {
            int start = candidate.start() + offset, end = candidate.end() + offset;
            if (start < 0 || end < start || end > raw.length()) {
                continue;
            }
            var range = StringRange.between(start, end);
            suggestions.add(
                candidate.tooltip().isPresent()
                    ? new Suggestion(
                        range,
                        candidate.replacement(),
                        new LiteralMessage(candidate.tooltip().orElseThrow())
                    )
                    : new Suggestion(range, candidate.replacement())
            );
        }
        return CompletableFuture.completedFuture(Suggestions.create(raw, suggestions));
    }
}
