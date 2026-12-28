package me.blueslime.meteor.serialization.api;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Supplier;

/** Strict codecs. Collections and optionals are immutable. No string-to-number coercion. */
public final class Codecs {
    private Codecs() {}

    public static final Codec<DataValue> VALUE = Codec.of(v -> v, v -> v);
    public static final Codec<DataValue.ObjectValue> OBJECT = Codec.of(
        v -> v,
        v -> {
            if (v instanceof DataValue.ObjectValue o) {
                return o;
            }
            throw expected("object");
        }
    );
    public static final Codec<String> STRING = Codec.of(
        DataValue::string,
        v -> {
            if (v instanceof DataValue.StringValue s) {
                return s.value();
            }
            throw expected("string");
        }
    );
    public static final Codec<Boolean> BOOLEAN = Codec.of(
        DataValue::bool,
        v -> {
            if (v instanceof DataValue.BooleanValue b) {
                return b.value();
            }
            throw expected("boolean");
        }
    );
    public static final Codec<BigDecimal> DECIMAL = Codec.of(
        DataValue::number,
        v -> {
            if (v instanceof DataValue.NumberValue n) {
                return n.value();
            }
            throw expected("number");
        }
    );
    public static final Codec<Integer> INT = DECIMAL
        .xmap(n -> exact("32-bit integer", n::intValueExact), BigDecimal::valueOf);
    public static final Codec<Long> LONG = DECIMAL
        .xmap(n -> exact("64-bit integer", n::longValueExact), BigDecimal::valueOf);
    public static final Codec<UUID> UUID = STRING.xmap(
        v -> {
            try {
                var id = java.util.UUID.fromString(v);
                if (!id.toString().equalsIgnoreCase(v)) {
                    throw expected("UUID");
                }
                return id;
            } catch (IllegalArgumentException ex) {
                throw expected("UUID");
            }
        },
        java.util.UUID::toString
    );

    public static <E extends Enum<E>> Codec<E> enumeration(Class<E> type) {
        Objects.requireNonNull(type);
        return STRING.xmap(
            v -> {
                try {
                    return Enum.valueOf(type, v);
                } catch (IllegalArgumentException e) {
                    throw expected(type.getSimpleName() + " enum constant");
                }
            },
            Enum::name
        );
    }

    public static <T> Codec<Optional<T>> optional(Codec<T> item) {
        Objects.requireNonNull(item);
        return Codec.of(
            v -> v.map(item::encode).orElseGet(DataValue::nil),
            v -> v == DataValue.nil() ? Optional.empty() : Optional.of(item.decode(v))
        );
    }

    public static <T> Codec<List<T>> list(Codec<T> item) {
        Objects.requireNonNull(item);
        return Codec.of(
            values -> DataValue.array(values.stream().map(item::encode).toList()),
            value -> {
                if (!(value instanceof DataValue.ArrayValue array)) {
                    throw expected("array");
                }
                var output = new ArrayList<T>(array.values().size());
                for (int i = 0; i < array.values().size(); i++) {
                    try {
                        output.add(item.decode(array.values().get(i)));
                    } catch (SerializationException e) {
                        throw new SerializationException(
                            "Invalid array item at index " + i + ": " + e.getMessage(),
                            e
                        );
                    }
                }
                return List.copyOf(output);
            }
        );
    }

    public static <T> Codec<Map<String, T>> map(Codec<T> item) {
        Objects.requireNonNull(item);
        return Codec.of(
            values -> {
                var output = new LinkedHashMap<String, DataValue>();
                values.forEach((k, v) -> output.put(k, item.encode(v)));
                return DataValue.object(output);
            },
            value -> {
                if (!(value instanceof DataValue.ObjectValue object)) {
                    throw expected("object");
                }
                var output = new LinkedHashMap<String, T>();
                object.values().forEach((k, v) -> output.put(k, item.decode(v)));
                return Collections.unmodifiableMap(output);
            }
        );
    }

    private static SerializationException expected(String description) {
        return new SerializationException("Expected " + description);
    }

    private static <T> T exact(String description, Supplier<T> conversion) {
        try {
            return conversion.get();
        } catch (ArithmeticException e) {
            throw expected(description);
        }
    }
}
