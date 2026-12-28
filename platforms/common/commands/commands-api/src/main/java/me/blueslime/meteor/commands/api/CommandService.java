package me.blueslime.meteor.commands.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.List;
import java.util.concurrent.CompletionStage;

/** Platform-neutral command bridge consumed by native adapters and plugin modules. */
public interface CommandService extends AutoCloseable {
    /**
     * Opens an owner-scoped command registration and callback lifecycle.
     */
    CommandScope openScope(NamespacedKey owner, CommandCallbackGate gate);

    default CommandScope openScope(NamespacedKey owner) {
        return openScope(owner, CommandCallbackGate.direct());
    }

    /**
     * Parses and dispatches command input for the supplied source. The result
     * completes according to the endpoint execution contract.
     */
    CompletionStage<CommandResult> dispatch(CommandSource source, String input);

    /**
     * Returns the permitted, bounded completion candidates for the current input.
     */
    List<CommandSuggestion> suggest(CommandSource source, String input);

    /**
     * Returns the current immutable command routing snapshot.
     */
    CommandRoutes routes();

    /** Detached descriptor admission, atomically fenced against route retirement/replacement. */
    default CompletionStage<CommandResult> dispatch(
        CommandRoute.Token route,
        CommandSource source,
        String input
    ) {
        return java.util.concurrent.CompletableFuture.completedStage(
            CommandResult.of(CommandStatus.UNSUPPORTED, "Token dispatch unavailable")
        );
    }

    default List<CommandSuggestion> suggest(
        CommandRoute.Token route,
        CommandSource source,
        String input
    ) {
        return List.of();
    }

    default boolean isCurrent(CommandRoute.Token token) {
        return routes().routes().stream().anyMatch(r -> r.token().equals(token));
    }

    /**
     * Notify native-owned listeners after publication and outside registry locks. Notifications may
     * coalesce. Read latest routes.
     */
    default AutoCloseable observeRoutes(Runnable listener) {
        throw new UnsupportedOperationException("Route observation unavailable");
    }

    @Override
    void close();
}
