package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.storage.api.StorageId;
import java.util.Objects;

/** Entity may be mutable, but the backing persisted document is a detached immutable value. */
public record StoredEntity<T>(
    StorageId id,
    long revision,
    T value
) {
    public StoredEntity {
        Objects.requireNonNull(id);
        Objects.requireNonNull(value);
        if (revision < 1) {
            throw new IllegalArgumentException("Revision");
        }
    }
}
