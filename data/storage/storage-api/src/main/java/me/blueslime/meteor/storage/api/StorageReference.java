package me.blueslime.meteor.storage.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.*;

/** Explicit detached reference. Resolution always checks collection and optional exact revision. */
public record StorageReference(
    NamespacedKey collection,
    StorageId id,
    OptionalLong revision
) {
    public StorageReference {
        Objects.requireNonNull(collection);
        Objects.requireNonNull(id);
        Objects.requireNonNull(revision);
        if (revision.isPresent() && revision.getAsLong() < 1) {
            throw new IllegalArgumentException("Revision");
        }
    }

    public static StorageReference to(StorageSchema schema, StorageId id) {
        return new StorageReference(schema.collection(), id, OptionalLong.empty());
    }

    public static StorageReference snapshot(StorageSchema schema, StorageDocument value) {
        return new StorageReference(
            schema.collection(),
            value.id(),
            OptionalLong.of(value.revision())
        );
    }
}
