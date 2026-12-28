package me.blueslime.meteor.commands.api;

import java.util.*;

/** One immutable executable endpoint with ordered typed arguments and explicit execution policy. */
public record CommandEndpoint(
    List<Argument<?>> arguments,
    CommandExecution execution,
    CommandHandler handler
) {
    public CommandEndpoint {
        arguments = List.copyOf(arguments);
        Objects.requireNonNull(execution);
        Objects.requireNonNull(handler);
        var names = new HashSet<String>();
        boolean optional = false;
        for (int i = 0; i < arguments.size(); i++) {
            var arg = arguments.get(i);
            if (!names.add(arg.key().name())) {
                throw new IllegalArgumentException("Duplicate argument: " + arg.key().name());
            }
            if (optional && arg.required()) {
                throw new IllegalArgumentException(
                    "Required argument follows optional: " + arg.key().name()
                );
            }
            if (arg.mode() == Argument.Mode.GREEDY && i != arguments.size() - 1) {
                throw new IllegalArgumentException("Greedy argument must be final");
            }
            if (!arg.required()) {
                optional = true;
            }
        }
    }

    public static CommandEndpoint of(
        CommandExecution execution,
        CommandHandler handler,
        Argument<?>... arguments
    ) {
        return new CommandEndpoint(List.of(arguments), execution, handler);
    }

    public String usage(List<String> path) {
        var result = new StringBuilder("/").append(String.join(" ", path));
        for (var arg : arguments) {
            result.append(' ').append(arg.required() ? '<' : '[').append(arg.key().name());
            if (arg.mode() == Argument.Mode.GREEDY) {
                result.append("...");
            }
            result.append(arg.required() ? '>' : ']');
        }
        return result.toString();
    }
}
