package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.serialization.api.DataValue;
import me.blueslime.meteor.storage.api.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Canonical unique-index values. Exact keys include rank. Alias keys are normalized string bytes.
 */
public final class UniqueKeys {
    public static final int MAX_KEY_BYTES = NativeIndex.MAX_KEY_BYTES + 1;
    public static final int MAX_PER_DOCUMENT = 128;
    private static final HexFormat HEX = HexFormat.of();

    private UniqueKeys() {}

    public record Key(
        String fieldHash,
        String hex
    ) {
        public Key {
            if (!Objects.requireNonNull(fieldHash).matches("[a-f0-9]{64}")
                || !Objects.requireNonNull(hex).matches("(?:[a-f0-9]{2}){1,513}")) {
                throw new IllegalArgumentException("Invalid index key");
            }
        }

        public byte[] bytes() {
            return HEX.parseHex(hex);
        }
    }

    public static List<StorageField<?>> fields(StorageSchema schema) {
        return schema.fields().values().stream()
            .filter(f -> f.uniquePolicy() != UniquePolicy.NONE)
            .toList();
    }

    public static boolean enabled(StorageSchema schema) {
        return schema.fields().values().stream()
            .anyMatch(f -> f.uniquePolicy() != UniquePolicy.NONE);
    }

    public static String fingerprint(StorageSchema schema) {
        var names = fields(schema).stream()
            .map(f -> NativeIndex.fieldKey(f.key()) + ":" + f.uniquePolicy().name())
            .sorted()
            .toList();
        return names.isEmpty() ? "" : ":unique-v1:" + String.join(",", names);
    }

    public static Key lookup(StorageField<?> field, DataValue value) {
        if (field.uniquePolicy() == UniquePolicy.NONE
            || value == null
            || value == DataValue.nil()) {
            throw new IllegalArgumentException(
                "Unique lookup requires a configured nonnull scalar key"
            );
        }
        byte[] bytes;
        if (field.uniquePolicy() == UniquePolicy.ALIAS) {
            if (!(value instanceof DataValue.StringValue s) || s.value().isBlank()) {
                throw new StorageException(
                    StorageException.Code.VALIDATION,
                    "Alias must be a nonblank string"
                );
            }
            var normalized = StoragePredicate.Text.normalize(s.value(), StoragePredicate.Case.INSENSITIVE)
                .getBytes(StandardCharsets.UTF_8);
            bytes = new byte[normalized.length + 1];
            bytes[0] = 4;
            System.arraycopy(normalized, 0, bytes, 1, normalized.length);
        } else {
            field.decode(value);
            var projected = NativeIndex.value(value);
            bytes = new byte[projected.key().length + 1];
            bytes[0] = (byte) projected.rank();
            System.arraycopy(projected.key(), 0, bytes, 1, bytes.length - 1);
        }
        if (bytes.length > MAX_KEY_BYTES) {
            throw new StorageException(
                StorageException.Code.CAPACITY,
                "Unique key exceeds " + MAX_KEY_BYTES + " bytes"
            );
        }
        return new Key(NativeIndex.fieldKey(field.key()), HEX.formatHex(bytes));
    }

    public static Set<Key> project(StorageSchema schema, DataValue.ObjectValue row) {
        if (!enabled(schema)) {
            return Set.of();
        }
        var keys = new LinkedHashSet<Key>();
        for (var field : fields(schema)) {
            var value = row.values().get(field.key());
            if (value == null || value == DataValue.nil()) {
                continue;
            }
            if (field.uniquePolicy() == UniquePolicy.ALIAS
                && value instanceof DataValue.ArrayValue array) {
                if (array.values().size() > MAX_PER_DOCUMENT) {
                    throw new StorageException(StorageException.Code.CAPACITY, "Too many aliases");
                }
                for (var alias : array.values()) {
                    if (!keys.add(lookup(field, alias))) {
                        throw new StorageException(
                            StorageException.Code.VALIDATION,
                            "Duplicate normalized alias in document: " + field.key()
                        );
                    }
                }
            } else {
                keys.add(lookup(field, value));
            }
            if (keys.size() > MAX_PER_DOCUMENT) {
                throw new StorageException(
                    StorageException.Code.CAPACITY,
                    "Too many unique keys in document"
                );
            }
        }
        return Collections.unmodifiableSet(keys);
    }
}
