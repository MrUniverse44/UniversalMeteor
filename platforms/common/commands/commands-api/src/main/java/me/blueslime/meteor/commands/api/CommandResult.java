package me.blueslime.meteor.commands.api;

import java.util.List;
import java.util.Objects;

/**
 * Neutral replies. Adapters render/deliver on the appropriate native affinity. No internal
 * throwable.
 */
public record CommandResult(
    CommandStatus status,
    List<String> messages,
    String usage
) {
    public CommandResult {
        Objects.requireNonNull(status);
        messages = List.copyOf(messages);
        usage = Objects.requireNonNullElse(usage, "");
    }

    public static CommandResult success(String... messages) {
        return new CommandResult(CommandStatus.SUCCESS, List.of(messages), "");
    }

    public static CommandResult of(CommandStatus status, String message) {
        return new CommandResult(status, List.of(message), "");
    }

    public static CommandResult usage(CommandStatus status, String message, String usage) {
        return new CommandResult(status, List.of(message), usage);
    }

    public boolean successful() {
        return status == CommandStatus.SUCCESS;
    }
}
