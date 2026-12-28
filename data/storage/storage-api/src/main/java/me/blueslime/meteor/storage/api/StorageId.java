package me.blueslime.meteor.storage.api;

import me.blueslime.meteor.serialization.api.DataValue;
import java.util.Objects;

/** Primary identity encoded as a non-null string or exact number. UUID codecs use strings. */
public record StorageId(
    DataValue value
) implements Comparable<StorageId> {
    public StorageId {
        Objects.requireNonNull(value);
        if (!(value instanceof DataValue.StringValue s && !s.value().isEmpty())
            && !(value instanceof DataValue.NumberValue)) {
            throw new StorageException(
                StorageException.Code.VALIDATION,
                "Storage identifier must be a nonempty string or number"
            );
        }
    }

    public static StorageId of(String value) {
        return new StorageId(DataValue.string(value));
    }

    @Override
    public int compareTo(StorageId other) {
        if (value instanceof DataValue.NumberValue n
            && other.value instanceof DataValue.NumberValue m) {
            return n.value().compareTo(m.value());
        }
        if (value instanceof DataValue.StringValue s
            && other.value instanceof DataValue.StringValue t) {
            return s.value().compareTo(t.value());
        }
        return value instanceof DataValue.NumberValue ? -1 : 1;
    }
}
