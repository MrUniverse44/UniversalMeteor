package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.serialization.api.SerializationLimits;
import java.util.Objects;

/** Bounded neutral reference engine. Persistent engines enforce additional native byte limits. */
public record StorageLimits(
    int maxDocuments,
    int maxPageSize,
    int maxPredicateNodes,
    int maxPredicateDepth,
    int maxMutationOperations,
    SerializationLimits documentLimits
) {
    public StorageLimits {
        if (maxDocuments < 1
            || maxPageSize < 1
            || maxPredicateNodes < 1
            || maxPredicateDepth < 1
            || maxPredicateDepth > 128
            || maxMutationOperations < 1) {
            throw new IllegalArgumentException("Invalid storage limits");
        }
        Objects.requireNonNull(documentLimits);
    }

    public static StorageLimits defaults() {
        return new StorageLimits(10_000, 1000, 256, 32, 64, SerializationLimits.DEFAULT);
    }
}
