package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;

/** Exact scalar array membership projection, duplicate elements coalesced per document. */
public final class ElementKeys {
    public static final int MAX_PER_DOCUMENT = 128;
    private static final HexFormat HEX = HexFormat.of();

    private ElementKeys() {}

    public record Key(
        String fieldHash,
        String hex
    ) {
        public byte[] bytes() {
            return HEX.parseHex(hex);
        }
    }

    public static List<StorageField<?>> fields(StorageSchema schema) {
        return schema.fields().values().stream().filter(StorageField::arrayIndexed).toList();
    }

    public static boolean enabled(StorageSchema schema) {
        return schema.fields().values().stream().anyMatch(StorageField::arrayIndexed);
    }

    public static String fingerprint(StorageSchema schema) {
        var keys = fields(schema).stream().map(f -> NativeIndex.fieldKey(f.key())).sorted().toList();
        return keys.isEmpty() ? "" : ":elements-v1:" + String.join(",", keys);
    }

    public static Key key(String field, DataValue value) {
        Objects.requireNonNull(value);
        var v = NativeIndex.value(value);
        var raw = v.key();
        var bytes = new byte[raw.length + 1];
        bytes[0] = (byte) v.rank();
        System.arraycopy(raw, 0, bytes, 1, raw.length);
        return new Key(NativeIndex.fieldKey(field), HEX.formatHex(bytes));
    }

    public static Set<Key> project(StorageSchema schema, DataValue.ObjectValue row) {
        if (!enabled(schema)) {
            return Set.of();
        }
        var result = new LinkedHashSet<Key>();
        for (var field : fields(schema)) {
            DataValue raw = row.values().get(field.key());
            if (raw == null || raw == DataValue.nil()) {
                continue;
            }
            if (!(raw instanceof DataValue.ArrayValue array)) {
                throw new StorageException(
                    StorageException.Code.VALIDATION,
                    "Indexed elements require an array: " + field.key()
                );
            }
            if (array.values().size() > MAX_PER_DOCUMENT) {
                throw new StorageException(
                    StorageException.Code.CAPACITY,
                    "Too many projected array elements"
                );
            }
            for (var value : array.values()) {
                result.add(key(field.key(), value));
            }
            if (result.size() > MAX_PER_DOCUMENT) {
                throw new StorageException(
                    StorageException.Code.CAPACITY,
                    "Array projection budget"
                );
            }
        }
        return Collections.unmodifiableSet(result);
    }
}
