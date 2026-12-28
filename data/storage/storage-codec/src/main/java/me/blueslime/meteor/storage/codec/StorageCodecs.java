package me.blueslime.meteor.storage.codec;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;
import java.util.function.*;

/** Reusable codecs and constructor-based immutable mapping plans. */
public final class StorageCodecs {
    private StorageCodecs() {}

    public static final Codec<BigInteger> BIG_INTEGER = Codecs.DECIMAL
        .xmap(BigDecimal::toBigIntegerExact, BigDecimal::new);

    /**
     * Canonical RFC 4648 representation. No driver/BSON dependency and no mutable-array aliasing.
     */
    public static final Codec<byte[]> BINARY = Codecs.STRING.xmap(
        text -> {
            byte[] decoded = Base64.getDecoder().decode(text);
            if (!Base64.getEncoder().encodeToString(decoded).equals(text)) {
                throw new SerializationException("Noncanonical Base64 binary");
            }
            return decoded;
        },
        bytes -> Base64.getEncoder().encodeToString(bytes)
    );

    /**
     * Read unique old Enum.toString labels while always writing the stable name. Opt-in for
     * migrations.
     */
    public static <E extends Enum<E>> Codec<E> legacyEnumeration(Class<E> type) {
        var names = new HashMap<String, E>();
        var ambiguous = new HashSet<String>();
        for (E constant : type.getEnumConstants()) {
            for (String label : List.of(constant.name(), constant.toString())) {
                E previous = names.putIfAbsent(label, constant);
                if (previous != null && previous != constant) {
                    ambiguous.add(label);
                }
            }
        }
        return Codecs.STRING.xmap(
            label -> {
                E result = names.get(label);
                if (result == null || ambiguous.contains(label)) {
                    throw new SerializationException("Unknown/ambiguous legacy enum label");
                }
                return result;
            },
            Enum::name
        );
    }

    public static final Codec<Short> SHORT = Codecs.DECIMAL.xmap(BigDecimal::shortValueExact, BigDecimal::valueOf);
    public static final Codec<Byte> BYTE = Codecs.DECIMAL.xmap(BigDecimal::byteValueExact, BigDecimal::valueOf);
    public static final Codec<Double> DOUBLE = Codecs.DECIMAL.xmap(
        v -> {
            double n = v.doubleValue();
            if (!Double.isFinite(n) || (n == 0 && v.signum() != 0)) {
                throw new SerializationException("Double overflow/underflow");
            }
            return n;
        },
        v -> {
            if (!Double.isFinite(v)) {
                throw new SerializationException("Non-finite double");
            }
            return BigDecimal.valueOf(v);
        }
    );
    public static final Codec<Float> FLOAT = Codecs.DECIMAL.xmap(
        v -> {
            float n = v.floatValue();
            if (!Float.isFinite(n) || (n == 0 && v.signum() != 0)) {
                throw new SerializationException("Float overflow/underflow");
            }
            return n;
        },
        v -> {
            if (!Float.isFinite(v)) {
                throw new SerializationException("Non-finite float");
            }
            return new BigDecimal(Float.toString(v));
        }
    );
    public static final Codec<Character> CHAR = Codecs.STRING.xmap(
        v -> {
            if (v.length() != 1) {
                throw new SerializationException("Expected one character");
            }
            return v.charAt(0);
        },
        String::valueOf
    );
    public static final Codec<NamespacedKey> NAMESPACED_KEY = Codecs.STRING
        .xmap(NamespacedKey::parse, NamespacedKey::toString);

    public static <E> Codec<Set<E>> set(Codec<E> item) {
        return Codecs.list(item)
            .xmap(
                values -> {
                    var set = new LinkedHashSet<>(values);
                    if (set.size() != values.size()) {
                        throw new SerializationException("Duplicate set element");
                    }
                    return Collections.unmodifiableSet(set);
                },
                List::copyOf
            );
    }

    /** Parse explicit scalar annotation defaults without coercing persisted document values. */
    public static <T> DataValue defaultValue(Codec<T> codec, String text) {
        List<DataValue> candidates = new ArrayList<>();
        candidates.add(DataValue.string(text));
        if (text.equals("true") || text.equals("false")) {
            candidates.add(DataValue.bool(Boolean.parseBoolean(text)));
        }
        if (text.equals("null")) {
            candidates.add(DataValue.nil());
        }
        try {
            candidates.add(DataValue.number(new BigDecimal(text)));
        } catch (NumberFormatException ignored) {}
        for (var value : candidates) {
            try {
                codec.decode(value);
                return value;
            } catch (RuntimeException ignored) {}
        }
        throw new StorageException(StorageException.Code.CODEC, "Invalid explicit storage default");
    }

    /**
     * Generated/reflection plans share literal key, default, optional and secondary identity rules.
     */
    public static <T> StorageField<T> field(
        String key,
        Codec<T> codec,
        boolean required,
        boolean nullable,
        boolean secondary,
        String rawDefault,
        boolean optionalType
    ) {
        var def = rawDefault.isEmpty()
            ? (optionalType && !required
                ? Optional.<DataValue>of(DataValue.nil())
                : Optional.<DataValue>empty())
            : Optional.of(defaultValue(codec, rawDefault));
        if (!required && !nullable && def.isEmpty()) {
            throw new IllegalArgumentException(
                "Optional non-null field requires a default: " + key
            );
        }
        return new StorageField<>(key, codec, required, nullable, false, secondary, def);
    }

    public static <T, I> Builder<T, I> builder(
        Class<T> type,
        NamespacedKey collection,
        int version,
        StorageField<I> id,
        Function<T, I> getter,
        Function<StorageValues, T> factory
    ) {
        return new Builder<>(type, collection, version, id, getter, factory);
    }

    private interface Binding<T> {
        StorageField<?> field();

        DataValue value(T model);
    }

    public static final class Builder<T, I> {
        private final Class<T> type;
        private final NamespacedKey collection;
        private final int version;
        private final StorageField<I> id;
        private final Function<T, I> getter;
        private final Function<StorageValues, T> factory;
        private final List<Binding<T>> bindings = new ArrayList<>();

        private Builder(
            Class<T> type,
            NamespacedKey collection,
            int version,
            StorageField<I> id,
            Function<T, I> getter,
            Function<StorageValues, T> factory
        ) {
            this.type = Objects.requireNonNull(type);
            this.collection = Objects.requireNonNull(collection);
            this.version = version;
            this.id = Objects.requireNonNull(id);
            this.getter = Objects.requireNonNull(getter);
            this.factory = Objects.requireNonNull(factory);
        }

        public <V> Builder<T, I> field(StorageField<V> field, Function<T, V> accessor) {
            Objects.requireNonNull(field);
            Objects.requireNonNull(accessor);
            bindings.add(
                new Binding<>() {
                    public StorageField<?> field() {
                        return field;
                    }

                    public DataValue value(T model) {
                        return field.encode(accessor.apply(model));
                    }
                }
            );
            return this;
        }

        public StorageCodec<T, I> build() {
            var fields = List.copyOf(bindings);
            var schema = new StorageSchema(
                collection,
                version,
                id,
                fields.stream().map(Binding::field).toList()
            );
            return new StorageCodec<>() {
                public Class<T> type() {
                    return type;
                }

                public StorageSchema schema() {
                    return schema;
                }

                public StorageField<I> identifier() {
                    return id;
                }

                public DataValue.ObjectValue encode(T model) {
                    Objects.requireNonNull(model);
                    try {
                        var data = new LinkedHashMap<String, DataValue>();
                        data.put("_id", id.encode(getter.apply(model)));
                        for (var binding : fields) {
                            data.put(binding.field().key(), binding.value(model));
                        }
                        var result = DataValue.object(data);
                        schema.validateStructure(result);
                        return result;
                    } catch (StorageException ex) {
                        throw ex;
                    } catch (RuntimeException ex) {
                        throw new StorageException(
                            StorageException.Code.CODEC,
                            "Object encoding failed for " + type.getName(),
                            ex
                        );
                    }
                }

                public T decode(DataValue.ObjectValue doc) {
                    try {
                        return Objects.requireNonNull(
                            factory.apply(new StorageValues(schema, doc)),
                            "Factory returned null"
                        );
                    } catch (StorageException ex) {
                        throw ex;
                    } catch (RuntimeException ex) {
                        throw new StorageException(
                            StorageException.Code.CODEC,
                            "Object decoding failed for " + type.getName(),
                            ex
                        );
                    }
                }
            };
        }
    }
}
