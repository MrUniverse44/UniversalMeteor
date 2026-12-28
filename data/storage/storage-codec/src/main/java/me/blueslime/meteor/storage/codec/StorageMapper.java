package me.blueslime.meteor.storage.codec;

import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.interfaces.StorageObject;
import java.lang.reflect.*;
import java.math.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/**
 * Scoped, typed format-neutral object mapper. Compiles and caches a graph of codecs. No global
 * classloader-retaining registry, no per-document reflective member scans, no dynamic class
 * tags/deserialization. Unknown types fail closed.
 */
public final class StorageMapper {
    private final Map<Type, Codec<?>> custom;
    private final Map<Class<?>, Function<String, ?>> defaults;
    private final Map<Class<?>, Supplier<? extends Collection<?>>> collections;
    private final Map<Class<?>, Supplier<? extends Map<?, ?>>> maps;
    private final Map<Class<?>, Codec<?>> keys;
    private final boolean legacyInput;
    private final SerializationLimits limits;
    private final Map<Type, Codec<?>> cache = new HashMap<>();
    private final ThreadLocal<EncodeGraph> encoding = new ThreadLocal<>();
    private final ThreadLocal<Boolean> decoding = new ThreadLocal<>();

    private StorageMapper(Builder builder) {
        custom = Map.copyOf(builder.custom);
        defaults = Map.copyOf(builder.defaults);
        collections = Map.copyOf(builder.collections);
        maps = Map.copyOf(builder.maps);
        keys = Map.copyOf(builder.keys);
        legacyInput = builder.legacyInput;
        limits = builder.limits;
    }

    /**
     * Creates a mapper with the standard codecs and default serialization limits.
     */
    public static StorageMapper standard() {
        return builder().build();
    }

    /**
     * Creates a configuration builder for mapper-scoped codecs, factories and limits.
     */
    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final Map<Type, Codec<?>> custom = new HashMap<>();
        private final Map<Class<?>, Function<String, ?>> defaults = new HashMap<>();
        private final Map<Class<?>, Supplier<? extends Collection<?>>> collections = new HashMap<>();
        private final Map<Class<?>, Supplier<? extends Map<?, ?>>> maps = new HashMap<>();
        private final Map<Class<?>, Codec<?>> keys = new HashMap<>();
        private boolean legacyInput;
        private SerializationLimits limits = SerializationLimits.DEFAULT;

        public <T> Builder codec(Class<T> type, Codec<T> value) {
            custom.put(type, Objects.requireNonNull(value));
            return this;
        }

        public <T> Builder codec(StorageTypeRef<T> type, Codec<T> value) {
            custom.put(type.type(), Objects.requireNonNull(value));
            return this;
        }

        /** Explicit annotation default conversion, not string coercion in normal data. */
        public <T> Builder defaultConverter(Class<T> type, Function<String, T> converter) {
            defaults.put(type, Objects.requireNonNull(converter));
            return this;
        }

        public <C extends Collection<?>> Builder collectionFactory(
            Class<C> type,
            Supplier<C> factory
        ) {
            collections.put(type, Objects.requireNonNull(factory));
            return this;
        }

        public <M extends Map<?, ?>> Builder mapFactory(Class<M> type, Supplier<M> factory) {
            maps.put(type, Objects.requireNonNull(factory));
            return this;
        }

        /**
         * Key codec must map a Java key to a reversible unique String (encode returns
         * DataValue.StringValue).
         */
        public <K> Builder mapKeyCodec(Class<K> type, Codec<K> codec) {
            keys.put(type, Objects.requireNonNull(codec));
            return this;
        }

        public Builder limits(SerializationLimits value) {
            limits = Objects.requireNonNull(value);
            return this;
        }

        /**
         * One-time legacy-input mode: tolerates documented v3 scalar string/boolean coercion
         * without overflow, resolves unique enum toString() labels and fills missing fields using
         * explicit defaults or Java defaults. Do not use as a production schema coercer.
         */
        public Builder legacyInput() {
            legacyInput = true;
            return this;
        }

        public StorageMapper build() {
            return new StorageMapper(this);
        }
    }

    boolean legacyInput() {
        return legacyInput;
    }

    @SuppressWarnings("unchecked")
    public synchronized <T> Codec<T> codec(Type type) {
        Objects.requireNonNull(type);
        var existing = cache.get(type);
        if (existing != null) {
            return (Codec<T>) existing;
        }
        var pending = new HashMap<Type, Codec<?>>();
        Codec<?> result = compile(type, pending);
        cache.putAll(
            pending
        ); // publish complete graph, not failed/half-initialized recursive
                               // placeholders
        return (Codec<T>) result;
    }

    public <T> Codec<T> codec(Class<T> type) {
        return codec((Type) type);
    }

    public <T> Codec<T> codec(StorageTypeRef<T> type) {
        return codec(type.type());
    }

    /**
     * Encodes a non-null value using the declared Java type and validates the result
     * against the configured serialization limits.
     *
     * <p>Example: {@code StorageMapper.standard().encode(42, Integer.class)}.
     */
    public <T> DataValue encode(T value, Class<T> type) {
        return encodeChecked(value, codec(type));
    }

    /**
     * Encodes a value with its complete generic type, including collection element
     * and map key or value types.
     */
    public <T> DataValue encode(T value, StorageTypeRef<T> type) {
        return encodeChecked(value, codec(type));
    }

    private <T> DataValue encodeChecked(T value, Codec<T> codec) {
        var data = codec.encode(value);
        limits.validate(data);
        return data;
    }

    /**
     * Validates detached data and reconstructs a value of the declared type.
     */
    public <T> T decode(DataValue value, Class<T> type) {
        limits.validate(value);
        return codec(type).decode(value);
    }

    /**
     * Reconstructs a generic Java value using the explicit type reference.
     */
    public <T> T decode(DataValue value, StorageTypeRef<T> type) {
        limits.validate(value);
        return codec(type).decode(value);
    }

    /**
     * Serializes a typed value using the selected document format. The mapper
     * does not depend on a particular persistence engine.
     */
    public <T> String write(T value, Class<T> type, DocumentFormat format) {
        return format.encode(encode(value, type));
    }

    public <T> String write(T value, StorageTypeRef<T> type, DocumentFormat format) {
        return format.encode(encode(value, type));
    }

    /**
     * Reads a document with the selected format and decodes it as the declared type.
     */
    public <T> T read(String text, Class<T> type, DocumentFormat format) {
        return decode(format.decode(text), type);
    }

    public <T> T read(String text, StorageTypeRef<T> type, DocumentFormat format) {
        return decode(format.decode(text), type);
    }

    /**
     * Explicit nullable standalone value, independent from storage schema required-field semantics.
     */
    public <T> DataValue encodeNullable(T value, Class<T> type) {
        return value == null ? DataValue.nil() : encode(value, type);
    }

    public <T> T decodeNullable(DataValue value, Class<T> type) {
        return value == DataValue.nil() ? null : decode(value, type);
    }

    /**
     * Read an explicitly declared legacy root envelope, not arbitrary object fields named v/list.
     */
    public <T> T readLegacyEnvelope(String text, Class<T> type, DocumentFormat format) {
        return decodeLegacyEnvelope(format.decode(text), (Type) type);
    }

    public <T> T readLegacyEnvelope(String text, StorageTypeRef<T> type, DocumentFormat format) {
        return decodeLegacyEnvelope(format.decode(text), type.type());
    }

    private <T> T decodeLegacyEnvelope(DataValue raw, Type type) {
        Class<?> target = StorageTypes.raw(type);
        String key = Collection.class.isAssignableFrom(target) ? "list" : "v";
        if (!(raw instanceof DataValue.ObjectValue object)
            || !object.values().keySet().equals(Set.of(key))) {
            throw new SerializationException("Expected exact legacy " + key + " envelope");
        }
        var value = object.get(key).orElseThrow();
        limits.validate(value);
        if (value == DataValue.nil() && !target.isPrimitive() && target != Optional.class) {
            return null;
        }
        return this.<T>codec(type).decode(value);
    }

    /**
     * Public typed equivalent of explicit v3 default conversion (normal persisted values remain
     * strict).
     */
    public <T> T convertDefault(Class<T> type, String text) {
        Codec<T> codec = codec(type);
        return codec.decode(annotationDefault(type, codec, text));
    }

    /**
     * Builds an entity codec bound to a collection, schema version and identity type.
     * The codec uses the same mapper configuration for nested values.
     */
    public <T extends StorageObject, I> StorageCodec<T, I> entity(
        Class<T> model,
        Class<I> idType,
        NamespacedKey collection,
        int version
    ) {
        return ReflectiveStorageCodecs.create(model, idType, collection, version, this);
    }

    @SuppressWarnings("unchecked")
    <T> DataValue annotationDefault(Type type, Codec<T> codec, String text) {
        Class<?> raw = StorageTypes.raw(type);
        Function<String, ?> converter = defaults.get(raw);
        return converter == null
            ? StorageCodecs.defaultValue(codec, text)
            : codec.encode((T) converter.apply(text));
    }

    private Codec<?> compile(Type type, Map<Type, Codec<?>> pending) {
        Codec<?> found = cache.get(type);
        if (found == null) {
            found = pending.get(type);
        }
        if (found != null) {
            return found;
        }
        Codec<?> registered = custom.get(type);
        if (registered != null) {
            pending.put(type, registered);
            return registered;
        }
        if (pending.size() >= 256) {
            throw new SerializationException(
                "Storage type graph exceeds 256 distinct nested types"
            );
        }
        Class<?> raw = StorageTypes.raw(type);
        Codec<?> scalar = scalar(raw);
        if (scalar != null) {
            pending.put(type, scalar);
            return scalar;
        }
        var holder = new GraphCodec();
        pending.put(type, holder);
        Codec<?> real;
        if (raw.isArray()) {
            real = array(StorageTypes.component(type), pending);
        } else if (raw == Optional.class) {
            real = optional(arguments(type, 1)[0], pending);
        } else if (Collection.class.isAssignableFrom(raw)) {
            real = collection(raw, arguments(type, 1)[0], pending);
        } else if (Map.class.isAssignableFrom(raw)) {
            Type[] args = arguments(type, 2);
            real = map(raw, args[0], args[1], pending);
        } else if (raw == Object.class) {
            real = dynamic(pending);
        } else {
            if (raw.isInterface()
                || Modifier.isAbstract(raw.getModifiers())
                || raw.isAnonymousClass()
                || raw.isLocalClass()
                || (raw.isMemberClass() && !Modifier.isStatic(raw.getModifiers()))
                || raw.getName().startsWith("java.")
                || raw.getName().startsWith("javax.")
                || raw.getName().startsWith("jdk.")) {
                throw unsupported(type);
            }
            real = ReflectiveObjectPlan.build(type, this, t -> compile(t, pending)).codec();
        }
        holder.delegate = objectCodec(real);
        return holder;
    }

    private Type[] arguments(Type type, int count) {
        if (type instanceof ParameterizedType p && p.getActualTypeArguments().length == count) {
            return p.getActualTypeArguments();
        }
        // Explicitly erased legacy root collections are data trees, never guessed application
        // classes.
        if (legacyInput
            && type instanceof Class<?> c
            && Collection.class.isAssignableFrom(c)
            && count == 1) {
            return new Type[] { Object.class };
        }
        if (legacyInput
            && type instanceof Class<?> c
            && Map.class.isAssignableFrom(c)
            && count == 2) {
            return new Type[] { String.class, Object.class };
        }
        throw new StorageException(
            StorageException.Code.UNSUPPORTED,
            "Use a concrete generic type for " + type.getTypeName()
        );
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private Codec<?> scalar(Class<?> type) {
        Codec<?> normal;
        if (type == String.class) {
            normal = Codecs.STRING;
        } else if (type == int.class || type == Integer.class) {
            normal = Codecs.INT;
        } else if (type == long.class || type == Long.class) {
            normal = Codecs.LONG;
        } else if (type == boolean.class || type == Boolean.class) {
            normal = Codecs.BOOLEAN;
        } else if (type == double.class || type == Double.class) {
            normal = StorageCodecs.DOUBLE;
        } else if (type == float.class || type == Float.class) {
            normal = StorageCodecs.FLOAT;
        } else if (type == short.class || type == Short.class) {
            normal = StorageCodecs.SHORT;
        } else if (type == byte.class || type == Byte.class) {
            normal = StorageCodecs.BYTE;
        } else if (type == char.class || type == Character.class) {
            normal = StorageCodecs.CHAR;
        } else if (type == byte[].class) {
            normal = StorageCodecs.BINARY;
        } else if (type == UUID.class) {
            normal = Codecs.UUID;
        } else if (type == BigDecimal.class) {
            normal = Codecs.DECIMAL;
        } else if (type == BigInteger.class) {
            normal = StorageCodecs.BIG_INTEGER;
        } else if (type == Number.class) {
            normal = Codec.<Number>of(
                n -> DataValue.number(new BigDecimal(n.toString())),
                Codecs.DECIMAL::decode
            );
        } else if (type == NamespacedKey.class) {
            normal = StorageCodecs.NAMESPACED_KEY;
        } else if (type == Instant.class) {
            normal = Codecs.STRING.xmap(Instant::parse, Instant::toString);
        } else if (type == Duration.class) {
            normal = Codecs.STRING.xmap(Duration::parse, Duration::toString);
        } else if (type == LocalDate.class) {
            normal = Codecs.STRING.xmap(LocalDate::parse, LocalDate::toString);
        } else if (type == LocalDateTime.class) {
            normal = Codecs.STRING.xmap(LocalDateTime::parse, LocalDateTime::toString);
        } else if (type == OffsetDateTime.class) {
            normal = Codecs.STRING.xmap(OffsetDateTime::parse, OffsetDateTime::toString);
        } else if (DataValue.class.isAssignableFrom(type)) {
            normal = Codec.of(v -> (DataValue) v, v -> type.cast(v));
        } else if (type.isEnum()) {
            normal = legacyInput
                ? StorageCodecs.legacyEnumeration((Class) type)
                : Codecs.enumeration((Class) type);
        } else {
            return null;
        }
        if (!legacyInput) {
            return normal;
        }
        if (type == boolean.class || type == Boolean.class) {
            return Codec.of(
                Codecs.BOOLEAN::encode,
                v -> {
                    if (v instanceof DataValue.NumberValue n
                        && (n.value().compareTo(BigDecimal.ZERO) == 0
                            || n.value().compareTo(BigDecimal.ONE) == 0)) {
                        return n.value().signum() != 0;
                    }
                    if (v instanceof DataValue.StringValue s
                        && (s.value().equalsIgnoreCase("true")
                            || s.value().equalsIgnoreCase("false"))) {
                        return Boolean.parseBoolean(s.value());
                    }
                    return Codecs.BOOLEAN.decode(v);
                }
            );
        }
        if (Number.class.isAssignableFrom(StorageTypeCodecs.boxed(type))) {
            Codec<Object> base = objectCodec(normal);
            return Codec.of(
                base::encode,
                v -> {
                    if (v instanceof DataValue.StringValue s) {
                        limits.checkNumber(s.value());
                        return base.decode(DataValue.number(new BigDecimal(s.value())));
                    }
                    return base.decode(v);
                }
            );
        }
        return normal;
    }

    @SuppressWarnings("unchecked")
    private static Codec<Object> objectCodec(Codec<?> value) {
        return (Codec<Object>) value;
    }

    private Codec<?> array(Type elementType, Map<Type, Codec<?>> pending) {
        var item = objectCodec(compile(elementType, pending));
        Class<?> component = StorageTypes.raw(elementType);
        return Codec.of(
            array -> {
                int size = Array.getLength(array);
                bound(size);
                var values = new ArrayList<DataValue>(size);
                for (int i = 0; i < size; i++) {
                    values.add(encodeItem(item, elementType, Array.get(array, i)));
                }
                return DataValue.array(values);
            },
            value -> {
                var list = asArray(value);
                Object result = Array.newInstance(component, list.size());
                bound(list.size());
                for (int i = 0; i < list.size(); i++) {
                    Array.set(result, i, decodeItem(item, elementType, list.get(i)));
                }
                return result;
            }
        );
    }

    private Codec<?> optional(Type elementType, Map<Type, Codec<?>> pending) {
        return Codecs.optional(objectCodec(compile(elementType, pending)));
    }

    private Codec<?> collection(Class<?> raw, Type elementType, Map<Type, Codec<?>> pending) {
        var item = objectCodec(compile(elementType, pending));
        Supplier<Collection<Object>> factory = collectionFactory(raw);
        boolean immutable = !legacyInput
            && !collections.containsKey(raw)
            && raw.isInterface()
            && Set.of(
                List.class,
                Collection.class,
                Set.class,
                SortedSet.class,
                NavigableSet.class
            )
                .contains(raw);
        return Codec.of(
            (Collection<?> values) -> {
                bound(values.size());
                var output = new ArrayList<DataValue>(values.size());
                for (Object value : values) {
                    output.add(encodeItem(item, elementType, value));
                }
                return DataValue.array(output);
            },
            value -> {
                var array = asArray(value);
                bound(array.size());
                Collection<Object> result = factory.get();
                if (!collections.containsKey(raw)
                    && (raw == CopyOnWriteArrayList.class
                        || raw == CopyOnWriteArraySet.class)) {
                    var decoded = new ArrayList<Object>(array.size());
                    for (DataValue child : array) {
                        decoded.add(decodeItem(item, elementType, child));
                    }
                    result = raw == CopyOnWriteArrayList.class
                        ? new CopyOnWriteArrayList<>(decoded)
                        : new CopyOnWriteArraySet<>(decoded);
                    if (result.size() != decoded.size()) {
                        throw new SerializationException("Duplicate collection element");
                    }
                } else {
                    for (DataValue child : array) {
                        Object decoded = decodeItem(item, elementType, child);
                        if (!result.add(decoded)) {
                            throw new SerializationException(
                                "Duplicate or rejected collection element"
                            );
                        }
                    }
                }
                if (!immutable) {
                    return result;
                }
                if (result instanceof NavigableSet<?> set) {
                    return Collections.unmodifiableNavigableSet(set);
                }
                if (result instanceof SortedSet<?> set) {
                    return Collections.unmodifiableSortedSet(set);
                }
                if (result instanceof Set<?> set) {
                    return Collections.unmodifiableSet(set);
                }
                if (result instanceof List<?> list) {
                    return Collections.unmodifiableList(list);
                }
                return Collections.unmodifiableCollection(result);
            }
        );
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private Supplier<Collection<Object>> collectionFactory(Class<?> raw) {
        Supplier<?> chosen = collections.get(raw);
        if (chosen == null) {
            chosen = switch (raw.getName()) {
            case "java.util.Collection", "java.util.List", "java.util.ArrayList" ->
                ArrayList::new;
            case "java.util.LinkedList", "java.util.Deque", "java.util.Queue" ->
                LinkedList::new;
            case "java.util.ArrayDeque" -> ArrayDeque::new;
            case "java.util.Set", "java.util.LinkedHashSet" -> LinkedHashSet::new;
            case "java.util.HashSet" -> HashSet::new;
            case "java.util.SortedSet", "java.util.NavigableSet", "java.util.TreeSet" ->
                TreeSet::new;
            case "java.util.concurrent.CopyOnWriteArrayList" ->
                CopyOnWriteArrayList::new;
            case "java.util.concurrent.CopyOnWriteArraySet" -> CopyOnWriteArraySet::new;
            default -> null;
            };
        }
        if (chosen == null) {
            throw unsupported(raw);
        }
        var supplier = chosen;
        return () -> {
            Object result = supplier.get();
            if (!raw.isInstance(result) || !(result instanceof Collection<?> c) || !c.isEmpty()) {
                throw new SerializationException(
                    "Collection factory must return new empty " + raw.getName()
                );
            }
            return (Collection) c;
        };
    }

    private Codec<?> map(Class<?> raw, Type keyType, Type valueType, Map<Type, Codec<?>> pending) {
        Class<?> keyClass = StorageTypes.raw(keyType);
        var customKey = keys.get(keyClass);
        var key = objectCodec(customKey == null ? compile(keyType, pending) : customKey);
        var item = objectCodec(compile(valueType, pending));
        if (keyClass == Object.class
            || keyClass.isArray()
            || Collection.class.isAssignableFrom(keyClass)
            || Map.class.isAssignableFrom(keyClass)) {
            throw unsupported(keyType);
        }
        Supplier<Map<Object, Object>> factory = mapFactory(raw);
        boolean immutable = !legacyInput
            && !maps.containsKey(raw)
            && raw.isInterface()
            && Set.of(Map.class, SortedMap.class, NavigableMap.class).contains(raw);
        return Codec.of(
            (Map<?, ?> values) -> {
                bound(values.size());
                var output = new LinkedHashMap<String, DataValue>();
                for (var entry : values.entrySet()) {
                    String name = keyText(
                        key.encode(
                            Objects.requireNonNull(
                                entry.getKey(),
                                "Null map key"
                            )
                        )
                    );
                    if (!Objects.equals(
                        entry.getKey(),
                        decodeKey(key, keyClass, name, customKey != null)
                    )) {
                        throw new SerializationException(
                            "Map key codec is not reversible: " + name
                        );
                    }
                    if (output.putIfAbsent(name, encodeItem(item, valueType, entry.getValue())) != null) {
                        throw new SerializationException("Duplicate encoded map key");
                    }
                }
                return DataValue.object(output);
            },
            value -> {
                if (!(value instanceof DataValue.ObjectValue object)) {
                    throw new SerializationException("Expected map object");
                }
                bound(object.values().size());
                var result = factory.get();
                object.values()
                    .forEach(
                        (name, child) -> {
                            Object decoded = decodeKey(key, keyClass, name, customKey != null);
                            if (result.containsKey(decoded)) {
                                throw new SerializationException(
                                    "Duplicate decoded map key"
                                );
                            }
                            result.put(decoded, decodeItem(item, valueType, child));
                        }
                    );
                if (!immutable) {
                    return result;
                }
                if (result instanceof NavigableMap<?, ?> map) {
                    return Collections.unmodifiableNavigableMap(map);
                }
                if (result instanceof SortedMap<?, ?> map) {
                    return Collections.unmodifiableSortedMap(map);
                }
                return Collections.unmodifiableMap(result);
            }
        );
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private Supplier<Map<Object, Object>> mapFactory(Class<?> raw) {
        Supplier<?> chosen = maps.get(raw);
        if (chosen == null) {
            chosen = switch (raw.getName()) {
            case "java.util.Map", "java.util.LinkedHashMap" -> LinkedHashMap::new;
            case "java.util.HashMap" -> HashMap::new;
            case "java.util.SortedMap", "java.util.NavigableMap", "java.util.TreeMap" ->
                TreeMap::new;
            case "java.util.concurrent.ConcurrentMap",
                "java.util.concurrent.ConcurrentHashMap" ->
                ConcurrentHashMap::new;
            default -> null;
            };
        }
        if (chosen == null) {
            throw unsupported(raw);
        }
        var supplier = chosen;
        return () -> {
            Object result = supplier.get();
            if (!raw.isInstance(result) || !(result instanceof Map<?, ?> m) || !m.isEmpty()) {
                throw new SerializationException(
                    "Map factory must return new empty " + raw.getName()
                );
            }
            return (Map) m;
        };
    }

    private static String keyText(DataValue value) {
        return switch (value) {
        case DataValue.StringValue s -> s.value();
        case DataValue.NumberValue n -> n.literal();
        case DataValue.BooleanValue b -> Boolean.toString(b.value());
        default ->
            throw new SerializationException(
                "Map key must encode a string, number or boolean"
            );
        };
    }

    private Object decodeKey(Codec<Object> codec, Class<?> raw, String name, boolean customKey) {
        DataValue encoded;
        if (customKey) {
            encoded = DataValue.string(name);
        } else if (Number.class.isAssignableFrom(StorageTypeCodecs.boxed(raw))) {
            limits.checkNumber(name);
            encoded = DataValue.number(new BigDecimal(name));
        } else if (raw == boolean.class || raw == Boolean.class) {
            if (!name.equals("true") && !name.equals("false")) {
                throw new SerializationException("Invalid boolean map key");
            }
            encoded = DataValue.bool(Boolean.parseBoolean(name));
        } else {
            encoded = DataValue.string(name);
        }
        Object decoded = codec.decode(encoded);
        if (!name.equals(keyText(codec.encode(decoded)))) {
            throw new SerializationException("Noncanonical map key: " + name);
        }
        return decoded;
    }

    private DataValue encodeItem(Codec<Object> codec, Type type, Object value) {
        var graph = encoding.get();
        if (graph != null && ++graph.nodes > limits.maxNodes()) {
            throw new SerializationException("Object mapping node limit");
        }
        if (value != null) {
            return codec.encode(value);
        }
        if (StorageTypes.raw(type).isPrimitive() || StorageTypes.raw(type) == Optional.class) {
            throw new SerializationException("Null primitive/Optional item");
        }
        return DataValue.nil();
    }

    private static Object decodeItem(Codec<Object> codec, Type type, DataValue value) {
        if (value != DataValue.nil()
            || StorageTypes.raw(type) == Optional.class
            || DataValue.class.isAssignableFrom(StorageTypes.raw(type))) {
            return codec.decode(value);
        }
        if (StorageTypes.raw(type).isPrimitive()) {
            throw new SerializationException("Null primitive item");
        }
        return null;
    }

    private static List<DataValue> asArray(DataValue value) {
        if (value instanceof DataValue.ArrayValue array) {
            return array.values();
        }
        throw new SerializationException("Expected array");
    }

    private void bound(int count) {
        if (count > limits.maxNodes()) {
            throw new SerializationException("Object mapping node limit");
        }
    }

    private Codec<?> dynamic(Map<Type, Codec<?>> pending) {
        Codec<Object> self = objectCodec(
            pending.get(
                Object.class
            )
        ); // recursive placeholder, no hot-path registry
                                                                     // lookup
        return Codec.<Object>of(
            value -> {
                if (value instanceof DataValue data) {
                    return data;
                }
                if (value instanceof String s) {
                    return DataValue.string(s);
                }
                if (value instanceof Boolean b) {
                    return DataValue.bool(b);
                }
                if (value instanceof Number n) {
                    return DataValue.number(new BigDecimal(n.toString()));
                }
                if (value instanceof Collection<?> c) {
                    bound(c.size());
                    var result = new ArrayList<DataValue>(c.size());
                    for (var child : c) {
                        result.add(child == null ? DataValue.nil() : self.encode(child));
                    }
                    return DataValue.array(result);
                }
                if (value instanceof Map<?, ?> m) {
                    bound(m.size());
                    var result = new LinkedHashMap<String, DataValue>();
                    m.forEach(
                        (k, v) -> {
                            if (!(k instanceof String s)) {
                                throw new SerializationException(
                                    "Dynamic map key must be String"
                                );
                            }
                            result.put(s, v == null ? DataValue.nil() : self.encode(v));
                        }
                    );
                    return DataValue.object(result);
                }
                if (value.getClass().isArray()) {
                    int n = Array.getLength(value);
                    bound(n);
                    var result = new ArrayList<DataValue>(n);
                    for (int i = 0; i < n; i++) {
                        Object child = Array.get(value, i);
                        result.add(child == null ? DataValue.nil() : self.encode(child));
                    }
                    return DataValue.array(result);
                }
                throw new SerializationException(
                    "Dynamic Object is limited to data-tree values; declare a concrete type"
                );
            },
            StorageMapper::dynamicDecode
        ); // standard scalar/list/map tree. No guessed application
                                          // classes
    }

    private static Object dynamicDecode(DataValue value) {
        return switch (value) {
        case DataValue.StringValue text -> text.value();
        case DataValue.NumberValue number -> number.value();
        case DataValue.BooleanValue bool -> bool.value();
        case DataValue.NullValue ignored -> DataValue.nil();
        case DataValue.ArrayValue array -> {
            var values = new ArrayList<Object>(array.values().size());
            for (var child : array.values()) {
                values.add(child == DataValue.nil() ? null : dynamicDecode(child));
            }
            yield Collections.unmodifiableList(values);
        }
        case DataValue.ObjectValue object -> {
            var values = new LinkedHashMap<String, Object>();
            object.values()
                .forEach(
                    (key, child) -> values.put(
                        key,
                        child == DataValue.nil()
                            ? null
                            : dynamicDecode(child)
                    )
                );
            yield Collections.unmodifiableMap(values);
        }
        };
    }

    private final class GraphCodec implements Codec<Object> {
        private Codec<Object> delegate;

        public DataValue encode(Object value) {
            Objects.requireNonNull(value);
            var graph = encoding.get();
            boolean first = graph == null;
            if (first) {
                graph = new EncodeGraph();
                encoding.set(graph);
            }
            try {
                if (graph.path.size() >= limits.maxDepth() || ++graph.nodes > limits.maxNodes()) {
                    throw new SerializationException("Object mapping graph limit");
                }
                if (graph.path.put(value, Boolean.TRUE) != null) {
                    throw new SerializationException(
                        "Cyclic object graph; use a reference ID or explicit codec"
                    );
                }
                try {
                    var result = delegate.encode(value);
                    if (first) {
                        limits.validate(result);
                    }
                    return result;
                } finally {
                    graph.path.remove(value);
                }
            } finally {
                if (first) {
                    encoding.remove();
                }
            }
        }

        public Object decode(DataValue value) {
            boolean first = decoding.get() == null;
            if (first) {
                limits.validate(value);
                decoding.set(Boolean.TRUE);
            }
            try {
                return delegate.decode(value);
            } finally {
                if (first) {
                    decoding.remove();
                }
            }
        }
    }

    private static final class EncodeGraph {
        final IdentityHashMap<Object, Boolean> path = new IdentityHashMap<>();
        int nodes;
    }

    private static StorageException unsupported(Type type) {
        return new StorageException(
            StorageException.Code.UNSUPPORTED,
            "No storage codec for " + type.getTypeName() + "; register a typed codec/factory"
        );
    }
}
