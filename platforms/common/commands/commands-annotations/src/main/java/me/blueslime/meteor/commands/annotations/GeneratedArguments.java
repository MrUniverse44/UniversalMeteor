package me.blueslime.meteor.commands.annotations;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.platforms.api.scheduler.ExecutionTarget;
import java.util.*;

/**
 * Runtime construction helpers for generated, direct-call command endpoints. No reflective
 * parameter scan.
 */
public final class GeneratedArguments {
    private final ArgumentRegistry registry;
    private final List<Argument<?>> arguments = new ArrayList<>();

    public GeneratedArguments(ArgumentRegistry registry) {
        this.registry = Objects.requireNonNull(registry);
    }

    public <T> ArgumentKey<T> add(
        String name,
        Class<T> type,
        boolean optional,
        boolean greedy,
        String use,
        String dynamic,
        List<String> listed,
        String tooltip
    ) {
        var key = ArgumentKey.of(name, type);
        var parser = registry.type(type, use);
        if (dynamic != null || listed != null) {
            ArgumentRegistry.Provider provider;
            if (dynamic != null) {
                provider = registry.provider(dynamic);
            } else {
                var candidates = listed.stream()
                    .map(
                        text -> tooltip.isEmpty()
                            ? ArgumentSuggestion.of(text)
                            : ArgumentSuggestion.of(text, tooltip)
                    )
                    .toList();
                provider = (source, parsed, prefix) -> candidates;
            }
            var delegate = parser;
            parser = new ArgumentType<>() {
                public T parse(String value) throws ArgumentParseException {
                    return delegate.parse(value);
                }

                public T parse(CommandSource source, ArgumentValues parsed, String value)
                    throws ArgumentParseException {
                    return delegate.parse(source, parsed, value);
                }

                public ArgumentSyntax syntax() {
                    return delegate.syntax();
                }

                public List<ArgumentSuggestion> suggestDetailed(
                    CommandSource source,
                    ArgumentValues parsed,
                    String prefix
                ) {
                    return provider.suggest(source, parsed, prefix);
                }
            };
        }
        arguments.add(
            new Argument<>(
                key,
                parser,
                !optional,
                greedy ? Argument.Mode.GREEDY : Argument.Mode.SINGLE
            )
        );
        return key;
    }

    public CommandEndpoint endpoint(Executor.Lane lane, CommandHandler handler) {
        var execution = switch (lane) {
        case SOURCE -> CommandExecution.source();
        case CALLER -> CommandExecution.caller();
        case ASYNC -> CommandExecution.async();
        case GLOBAL -> CommandExecution.target(ExecutionTarget.global());
        };
        return new CommandEndpoint(arguments, execution, handler);
    }

    public static CommandResult result(Object value) {
        if (value instanceof CommandResult result) {
            return result;
        }
        if (value instanceof String message) {
            return CommandResult.success(message);
        }
        throw new IllegalStateException("Executor returned null");
    }
}
