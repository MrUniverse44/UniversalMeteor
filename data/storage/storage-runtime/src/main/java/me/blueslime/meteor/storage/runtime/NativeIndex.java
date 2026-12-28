package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.serialization.api.DataValue;
import me.blueslime.meteor.storage.api.*;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Format v1 portable scalar index projection. Binary ordering exactly matches Java's scalar
 * comparator (including exact decimal, signed exponent, UTF-16 code-unit order). Indexed values are
 * bounded at write time, not silently truncated at query time.
 */
public final class NativeIndex {
    public static final int FORMAT = 1;
    public static final int MAX_KEY_BYTES = 512;
    public static final int MAX_FIELDS = 32;
    private static final HexFormat HEX = HexFormat.of();

    private NativeIndex() {}

    public record Value(
        int rank,
        byte[] key,
        byte[] original,
        byte[] folded
    ) {
        public Value {
            key = key.clone();
            original = original.clone();
            folded = folded.clone();
        }

        @Override
        public byte[] key() {
            return key.clone();
        }

        @Override
        public byte[] original() {
            return original.clone();
        }

        @Override
        public byte[] folded() {
            return folded.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Value v
                && rank == v.rank
                && Arrays.equals(key, v.key)
                && Arrays.equals(original, v.original)
                && Arrays.equals(folded, v.folded);
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                rank,
                Arrays.hashCode(key),
                Arrays.hashCode(original),
                Arrays.hashCode(folded)
            );
        }

        public String hexKey() {
            return HEX.formatHex(key);
        }

        public String originalText() {
            return new String(original, StandardCharsets.UTF_8);
        }

        public String foldedText() {
            return new String(folded, StandardCharsets.UTF_8);
        }
    }

    public static String fieldKey(String field) {
        return StorageEncoding.hash(field);
    }

    public static List<String> fields(StorageSchema schema) {
        return schema.indexes().stream().map(StorageField::key).sorted().toList();
    }

    public static String pathKey(StoragePath path) {
        var encoded = new StringBuilder("meteor:path:v1:");
        for (var segment : path.segments()) {
            encoded.append(segment.length()).append(':').append(segment);
        }
        return StorageEncoding.hash(encoded.toString());
    }

    public static List<StoragePath> paths(StorageSchema schema) {
        return schema.fields().values().stream()
            .flatMap(f -> f.pathIndexes().stream())
            .sorted(Comparator.comparing(NativeIndex::pathKey))
            .toList();
    }

    public static List<String> scalarHashes(StorageSchema schema) {
        var hashes = new ArrayList<String>();
        fields(schema).forEach(f -> hashes.add(fieldKey(f)));
        paths(schema).forEach(p -> hashes.add(pathKey(p)));
        if (hashes.size() > MAX_FIELDS || new HashSet<>(hashes).size() != hashes.size()) {
            throw new StorageException(
                StorageException.Code.CAPACITY,
                "Too many or duplicate scalar index projections"
            );
        }
        return List.copyOf(hashes);
    }

    public static String fingerprint(StorageSchema schema) {
        return StorageEncoding.hash(
            "meteor-native-index:"
                + FORMAT
                + ":"
                + String.join(",", scalarHashes(schema))
                + UniqueKeys.fingerprint(schema)
                + ElementKeys.fingerprint(schema)
        );
    }

    /** Immutable projection metadata computed once per opened backend, not once per write. */
    public static final class Layout {
        private final Map<String, List<String>> projections;
        private final String fingerprint;

        public Layout(StorageSchema schema) {
            var map = new LinkedHashMap<String, List<String>>();
            for (var field : NativeIndex.fields(schema)) {
                map.put(fieldKey(field), List.of(field));
            }
            for (var path : NativeIndex.paths(schema)) {
                if (map.putIfAbsent(pathKey(path), path.segments()) != null) {
                    throw new StorageException(
                        StorageException.Code.VALIDATION,
                        "Index path hash collision"
                    );
                }
            }
            projections = Collections.unmodifiableMap(map);
            fingerprint = NativeIndex.fingerprint(schema);
        }

        public String fingerprint() {
            return fingerprint;
        }

        public int size() {
            return projections.size();
        }

        public Map<String, Value> project(DataValue.ObjectValue row) {
            var result = new LinkedHashMap<String, Value>();
            projections.forEach(
                (hash, path) -> {
                    DataValue current = row;
                    for (var segment : path) {
                        if (!(current instanceof DataValue.ObjectValue object)) {
                            current = null;
                            break;
                        }
                        current = object.values().get(segment);
                        if (current == null) {
                            break;
                        }
                    }
                    try {
                        result.put(hash, value(current));
                    } catch (StorageException failure) {
                        throw new StorageException(
                            failure.code(),
                            "Native scalar index field "
                                + path
                                + ": "
                                + failure.getMessage(),
                            failure
                        );
                    }
                }
            );
            return Collections.unmodifiableMap(result);
        }
    }

    public static Map<String, Value> project(StorageSchema schema, DataValue.ObjectValue row) {
        return new Layout(schema).project(row);
    }

    public static Value value(DataValue value) {
        var empty = new byte[0];
        if (value == null) {
            return new Value(0, empty, empty, empty);
        }
        if (value == DataValue.nil()) {
            return new Value(1, empty, empty, empty);
        }
        if (value instanceof DataValue.BooleanValue b) {
            return new Value(2, new byte[] { (byte) (b.value() ? 1 : 0) }, empty, empty);
        }
        if (value instanceof DataValue.NumberValue n) {
            return new Value(3, bounded(decimal(n.value())), empty, empty);
        }
        if (value instanceof DataValue.StringValue s) {
            byte[] key = bounded(s.value().getBytes(StandardCharsets.UTF_16BE));
            byte[] original = bounded(s.value().getBytes(StandardCharsets.UTF_8));
            byte[] folded = bounded(
                StoragePredicate.Text.normalize(
                    s.value(),
                    StoragePredicate.Case.INSENSITIVE
                )
                    .getBytes(StandardCharsets.UTF_8)
            );
            return new Value(4, key, original, folded);
        }
        throw new StorageException(
            StorageException.Code.UNSUPPORTED,
            "Native ordered index supports only scalar, null, or missing values; mark complex fields unindexed"
        );
    }

    private static byte[] bounded(byte[] bytes) {
        if (bytes.length > MAX_KEY_BYTES) {
            throw new StorageException(
                StorageException.Code.CAPACITY,
                "Index value exceeds "
                    + MAX_KEY_BYTES
                    + " encoded bytes; use an unindexed field for large values"
            );
        }
        return bytes;
    }

    private static byte[] decimal(BigDecimal number) {
        if (number.signum() == 0) {
            return new byte[] { 1 };
        }
        String digits = number.unscaledValue().abs().toString();
        boolean negative = number.signum() < 0;
        long exponent = (long) number.precision() - number.scale() - 1;
        byte[] key = ByteBuffer.allocate(1 + Long.BYTES + digits.length() + 1)
            .put((byte) (negative ? 0 : 2))
            .putLong(exponent ^ Long.MIN_VALUE)
            .put(digits.getBytes(StandardCharsets.US_ASCII))
            .put((byte) 0)
            .array();
        if (negative) {
            for (int i = 1; i < key.length; i++) {
                key[i] = (byte) ~key[i];
            }
        }
        return key;
    }

    public static boolean countSupported(StorageSchema schema, StoragePredicate predicate) {
        return switch (predicate) {
        case StoragePredicate.All ignored -> true;
        case StoragePredicate.Compare(var key, var op, var operand) ->
            indexed(schema, key) && scalarOperand(operand);
        case StoragePredicate.Exists(var key, var ignored) -> indexed(schema, key);
        case StoragePredicate.In(var key, var values) ->
            indexed(schema, key) && values.stream().allMatch(NativeIndex::scalarOperand);
        case StoragePredicate.Text(var key, var match, var text, var mode) ->
            indexed(schema, key)
                && text.getBytes(StandardCharsets.UTF_8).length <= MAX_KEY_BYTES
                && StoragePredicate.Text.normalize(text, mode)
                    .getBytes(StandardCharsets.UTF_8).length <= MAX_KEY_BYTES;
        case StoragePredicate.Contains c ->
            schema.field(c.key()).arrayIndexed() && scalarOperand(c.element());
        case StoragePredicate.Nested n ->
            schema.field(n.path().root()).pathIndexes().contains(n.path())
                && leafSupported(n.leaf());
        case StoragePredicate.After a ->
            a.cursor().order().stream().allMatch(o -> indexed(schema, o.key()))
                && a.cursor().position().stream()
                    .allMatch(v -> v.isEmpty() || scalarOperand(v.get()));
        case StoragePredicate.And(var terms) ->
            terms.stream().allMatch(t -> countSupported(schema, t));
        case StoragePredicate.Or(var terms) ->
            terms.stream().allMatch(t -> countSupported(schema, t));
        case StoragePredicate.Not(var term) -> countSupported(schema, term);
        };
    }

    public static boolean querySupported(StorageSchema schema, StorageQuery query) {
        return query.order().size() <= 8
            && countSupported(schema, query.filter())
            && query.order().stream().allMatch(o -> indexed(schema, o.key()));
    }

    private static boolean leafSupported(StoragePredicate p) {
        return switch (p) {
        case StoragePredicate.Compare c -> scalarOperand(c.operand());
        case StoragePredicate.Exists ignored -> true;
        case StoragePredicate.In in ->
            in.values().stream().allMatch(NativeIndex::scalarOperand);
        case StoragePredicate.Text t ->
            t.value().getBytes(StandardCharsets.UTF_8).length <= MAX_KEY_BYTES
                && t.normalized().getBytes(StandardCharsets.UTF_8).length <= MAX_KEY_BYTES;
        default -> false;
        };
    }

    private static boolean indexed(StorageSchema schema, String key) {
        return schema.field(key).queryIndexed();
    }

    private static boolean scalarOperand(DataValue value) {
        try {
            value(value);
            return true;
        } catch (StorageException ignored) {
            return false;
        }
    }
}
