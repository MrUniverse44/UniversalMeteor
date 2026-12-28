package me.blueslime.meteor.commands.runtime;

import java.time.Duration;
import java.util.Objects;

/** Limits admission and input/tree complexity before any extension callback runs. */
public record CommandLimits(
    int maxRoots,
    int maxNodesPerTree,
    int maxDepth,
    int maxInputChars,
    int maxTokens,
    int maxSuggestions,
    int maxOutstanding,
    int maxPerScope,
    Duration closeTimeout
) {
    public CommandLimits {
        if (maxRoots <= 0
            || maxNodesPerTree <= 0
            || maxDepth <= 0
            || maxInputChars <= 0
            || maxTokens <= 0
            || maxSuggestions <= 0
            || maxOutstanding <= 0
            || maxPerScope <= 0
            || maxPerScope > maxOutstanding) {
            throw new IllegalArgumentException("Invalid command limits");
        }
        Objects.requireNonNull(closeTimeout);
        if (closeTimeout.isZero() || closeTimeout.isNegative()) {
            throw new IllegalArgumentException("Invalid close timeout");
        }
        closeTimeout.toNanos();
    }

    public static CommandLimits defaults() {
        return new CommandLimits(1024, 256, 32, 4096, 64, 64, 256, 32, Duration.ofSeconds(5));
    }
}
