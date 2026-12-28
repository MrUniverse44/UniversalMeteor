package me.blueslime.meteor.commands.api;

import java.util.Objects;
import java.util.Optional;

/** Plain detached candidate. Tooltip is optional client presentation, not a permission grant. */
public record ArgumentSuggestion(
    String text,
    Optional<String> tooltip
) {
    public ArgumentSuggestion {
        Objects.requireNonNull(text);
        Objects.requireNonNull(tooltip);
    }

    public static ArgumentSuggestion of(String text) {
        return new ArgumentSuggestion(text, Optional.empty());
    }

    public static ArgumentSuggestion of(String text, String tooltip) {
        return new ArgumentSuggestion(text, Optional.of(tooltip));
    }
}
