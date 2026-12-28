package me.blueslime.meteor.commands.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Objects;

/** Stable namespaced identity plus the unqualified root literal and aliases. */
public record CommandDefinition(
    NamespacedKey id,
    CommandNode root
) {
    public CommandDefinition {
        Objects.requireNonNull(id);
        Objects.requireNonNull(root);
    }
}
