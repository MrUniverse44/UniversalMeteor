package me.blueslime.meteor.standalone.commands;

import me.blueslime.meteor.commands.api.CommandSource;
import me.blueslime.meteor.platforms.api.scheduler.ExecutionTarget;
import java.util.*;

/**
 * Explicit standalone console identity. Administrator bypass is opt-in for a trusted local
 * operator.
 */
public record ConsoleSource(
    String identity,
    Set<String> permissions,
    boolean administrator
)
    implements CommandSource {
    public ConsoleSource {
        if (Objects.requireNonNull(identity).isBlank()) {
            throw new IllegalArgumentException("Blank console identity");
        }
        permissions = Set.copyOf(permissions);
    }

    public static ConsoleSource restricted(String identity, Set<String> permissions) {
        return new ConsoleSource(identity, permissions, false);
    }

    public static ConsoleSource localAdministrator(String identity) {
        return new ConsoleSource(identity, Set.of(), true);
    }

    @Override
    public Kind kind() {
        return Kind.CONSOLE;
    }

    @Override
    public boolean hasPermission(String permission) {
        return administrator || permissions.contains(permission);
    }

    @Override
    public Optional<ExecutionTarget> affinity() {
        return Optional.of(ExecutionTarget.global());
    }
}
