package me.blueslime.meteor.storage.migration;

import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.serialization.json.JsonFormat;
import java.math.*;
import java.nio.*;
import java.nio.charset.*;
import java.security.*;
import java.util.*;

/**
 * Explicit legacy BSON/JSON interpretation. Unsupported BSON values need an application mapping.
 */
public final class LegacyValues {
    private LegacyValues() {}

    private static final JsonFormat JSON = new JsonFormat();

    public static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    public static byte[] utf8(String text) {
        try {
            var buffer = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text));
            var bytes = new byte[buffer.remaining()];
            buffer.get(bytes);
            return bytes;
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("Invalid Unicode legacy data", e);
        }
    }

    public static String utf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("Invalid UTF-8 legacy document", e);
        }
    }

    public static DataValue.ObjectValue json(byte[] bytes, MigrationLimits limits) {
        if (bytes.length > limits.recordBytes()) {
            throw new IllegalArgumentException("Legacy record size limit");
        }
        var value = JSON.decode(utf8(bytes));
        if (value instanceof DataValue.ObjectValue row) {
            return row;
        }
        throw new IllegalArgumentException("Legacy entity must be a document");
    }

    public static byte[] canonical(DataValue value) {
        SerializationLimits.DEFAULT.validate(value);
        return utf8(JSON.encode(sorted(value)));
    }

    private static DataValue sorted(DataValue value) {
        return switch (value) {
        case DataValue.ObjectValue object -> {
            var copy = new TreeMap<String, DataValue>();
            object.values().forEach((k, v) -> copy.put(k, sorted(v)));
            yield DataValue.object(copy);
        }
        case DataValue.ArrayValue array ->
            DataValue.array(array.values().stream().map(LegacyValues::sorted).toList());
        default -> value;
        };
    }

    public static DataValue normalize(DataValue value) {
        return switch (value) {
        case DataValue.ObjectValue object -> {
            if (object.values().size() == 1) {
                var entry = object.values().entrySet().iterator().next();
                String key = entry.getKey();
                if (Set.of("$numberInt", "$numberLong", "$numberDouble", "$numberDecimal")
                    .contains(key)) {
                    if (!(entry.getValue() instanceof DataValue.StringValue s)) {
                        throw new IllegalArgumentException("Invalid BSON numeric tag");
                    }
                    SerializationLimits.DEFAULT.checkNumber(s.value());
                    BigDecimal n;
                    try {
                        n = new BigDecimal(s.value());
                        if (key.equals("$numberInt")) {
                            n.intValueExact();
                        }
                        if (key.equals("$numberLong")) {
                            n.longValueExact();
                        }
                        if (key.equals("$numberDouble") && !Double.isFinite(n.doubleValue())) {
                            throw new ArithmeticException("Nonfinite BSON double");
                        }
                    } catch (NumberFormatException | ArithmeticException e) {
                        throw new IllegalArgumentException(
                            "Invalid or unsupported BSON numeric value",
                            e
                        );
                    }
                    yield DataValue.number(n);
                }
            }
            var copy = new LinkedHashMap<String, DataValue>();
            object.values()
                .forEach(
                    (k, v) -> {
                        if (k.startsWith("$") || k.equals("_cyclic_ref")) {
                            throw new IllegalArgumentException(
                                "Legacy special BSON/cyclic value requires an explicit field mapping: "
                                    + k
                            );
                        }
                        copy.put(k, normalize(v));
                    }
                );
            yield DataValue.object(copy);
        }
        case DataValue.ArrayValue array ->
            DataValue.array(array.values().stream().map(LegacyValues::normalize).toList());
        case DataValue.StringValue string -> {
            if (string.value().startsWith("$binary:")) {
                throw new IllegalArgumentException(
                    "Legacy YAML binary value requires explicit field mapping"
                );
            }
            yield string;
        }
        default -> value;
        };
    }

    /**
     * Explicit transform for v3 byte[] representations only (BSON subtype 00 or YAML $binary:
     * string).
     */
    public static DataValue binaryBase64(DataValue raw) {
        String base64;
        if (raw instanceof DataValue.StringValue s && s.value().startsWith("$binary:")) {
            base64 = s.value().substring("$binary:".length());
        } else if (raw instanceof DataValue.ObjectValue object
            && object.values().keySet().equals(Set.of("$binary"))
            && object.get("$binary").orElseThrow() instanceof DataValue.ObjectValue binary
            && binary.values().keySet().equals(Set.of("base64", "subType"))
            && binary.get("subType").orElseThrow().equals(DataValue.string("00"))
            && binary.get("base64").orElseThrow() instanceof DataValue.StringValue text) {
            base64 = text.value();
        } else {
            throw new IllegalArgumentException("Not a v3 byte[] binary representation");
        }
        return DataValue.string(
            Base64.getEncoder().encodeToString(Base64.getDecoder().decode(base64))
        );
    }

    public static String scalarText(DataValue value) {
        return switch (normalize(value)) {
        case DataValue.StringValue s -> s.value();
        case DataValue.NumberValue n -> n.literal();
        case DataValue.BooleanValue b -> Boolean.toString(b.value());
        default -> throw new IllegalArgumentException("Legacy name must be a scalar");
        };
    }

    public static String normalizedAlias(String alias) {
        if (alias == null || alias.isBlank()) {
            throw new IllegalArgumentException("Empty legacy alias");
        }
        return alias.toLowerCase(Locale.ENGLISH);
    }

    public static DataValue.ObjectValue verifyPhysicalId(
        String id,
        DataValue.ObjectValue row,
        boolean mayFillMissing
    ) {
        if (id == null || id.isEmpty()) {
            throw new IllegalArgumentException("Missing physical ID");
        }
        if (row.get("_id").isEmpty()) {
            if (!mayFillMissing) {
                throw new IllegalArgumentException("Missing payload identifier");
            }
            return row.with("_id", DataValue.string(id));
        }
        var raw = normalize(row.get("_id").orElseThrow());
        if (!(raw instanceof DataValue.StringValue || raw instanceof DataValue.NumberValue)
            || !scalarText(raw).equals(id)) {
            throw new IllegalArgumentException("Physical and payload IDs disagree");
        }
        return row;
    }
}
