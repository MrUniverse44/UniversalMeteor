package me.blueslime.meteor.storage.api;

import me.blueslime.meteor.serialization.api.DataValue;
import java.util.Objects;

/** Revision is envelope metadata, not a mutable entity field. */
public record StorageDocument(
    StorageId id,
    long revision,
    DataValue.ObjectValue data
) {
    public StorageDocument {
        Objects.requireNonNull(id);
        Objects.requireNonNull(data);
        if (revision < 1 || !data.get("_id").orElse(DataValue.nil()).equals(id.value())) {
            throw new StorageException(
                StorageException.Code.VALIDATION,
                "Inconsistent document ID/revision"
            );
        }
    }
}
