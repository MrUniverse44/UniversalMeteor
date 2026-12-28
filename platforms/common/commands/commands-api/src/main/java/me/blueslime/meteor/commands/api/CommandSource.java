package me.blueslime.meteor.commands.api;

import me.blueslime.meteor.platforms.api.scheduler.ExecutionTarget;
import java.util.Optional;

/**
 * Native adapters expose a safe source view, not a raw player/sender. Permission evaluation must be
 * thread safe and must fail closed on unavailable authorization. An adapter can capture a
 * permission snapshot but must document its lifetime.
 */
public interface CommandSource {
    enum Kind {
        PLAYER,
        CONSOLE,
        REMOTE,
        OTHER
    }

    String identity();

    Kind kind();

    boolean hasPermission(String permission);

    /**
     * Session/host guard. Native adapters revalidate on every admission, suggestion and execution.
     */
    default boolean isCurrent() {
        return true;
    }

    default Optional<ExecutionTarget> affinity() {
        return Optional.empty();
    }
}
