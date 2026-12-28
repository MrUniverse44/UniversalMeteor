package me.blueslime.meteor.commands.api;

import java.util.Objects;
import java.util.Optional;

/** Replacement offsets are UTF-16 indices into the supplied input. */
public record CommandSuggestion(
    int start,
    int end,
    String replacement,
    Optional<String> tooltip
) {
    public CommandSuggestion {
        if (start < 0 || end < start) {
            throw new IllegalArgumentException("Invalid replacement range");
        }
        Objects.requireNonNull(replacement);
        Objects.requireNonNull(tooltip);
    }

    public CommandSuggestion(int start, int end, String replacement) {
        this(start, end, replacement, Optional.empty());
    }
}
