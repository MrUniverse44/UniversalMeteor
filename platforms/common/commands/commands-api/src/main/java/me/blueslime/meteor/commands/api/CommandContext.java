package me.blueslime.meteor.commands.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;

/** Immutable invocation data. Cancellation is cooperative for native callbacks. */
public record CommandContext(
    CommandSource source,
    NamespacedKey command,
    List<String> path,
    ArgumentValues arguments,
    Cancellation cancellation
) {
    @FunctionalInterface
    public interface Cancellation {
        boolean requested();

        default void checkpoint() {
            if (requested()) {
                throw new CancellationException("Command cancelled");
            }
        }
    }

    public CommandContext {
        Objects.requireNonNull(source);
        Objects.requireNonNull(command);
        path = List.copyOf(path);
        Objects.requireNonNull(arguments);
        Objects.requireNonNull(cancellation);
    }

    public <T> T argument(ArgumentKey<T> key) {
        return arguments.require(key);
    }

    public <T> java.util.Optional<T> optional(ArgumentKey<T> key) {
        return arguments.find(key);
    }
}
