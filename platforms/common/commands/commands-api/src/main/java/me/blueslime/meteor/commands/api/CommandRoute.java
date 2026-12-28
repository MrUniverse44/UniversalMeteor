package me.blueslime.meteor.commands.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.List;
import java.util.Objects;

/** Scalar native tree description. Generation fences stale native trees after replacement. */
public record CommandRoute(
    NamespacedKey id,
    NamespacedKey owner,
    List<String> labels,
    String description,
    long generation,
    CommandTree tree
) {
    public record Token(
        NamespacedKey id,
        long generation
    ) {
        public Token {
            Objects.requireNonNull(id);
            if (generation < 1) {
                throw new IllegalArgumentException("Invalid route generation");
            }
        }
    }

    public CommandRoute {
        Objects.requireNonNull(id);
        Objects.requireNonNull(owner);
        labels = List.copyOf(labels);
        Objects.requireNonNull(description);
        Objects.requireNonNull(tree);
        if (generation < 1 || !labels.equals(tree.labels())) {
            throw new IllegalArgumentException("Invalid route metadata");
        }
    }

    public Token token() {
        return new Token(id, generation);
    }
}
