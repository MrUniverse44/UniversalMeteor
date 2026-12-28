package me.blueslime.meteor.storage.codec;

import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.interfaces.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.Function;

/** One explicit object shape, shared by root storage-entity and nested-value mapping. */
final class ReflectiveObjectPlan {
    private static final Object UNSET = new Object();

    static final class Member {
        final Field field;
        final Type type;
        final String key;
        final Codec<Object> codec;
        final boolean identity, secondary, optionalType, indexed, unindexed;
        final UniquePolicy uniquePolicy;
        final List<String> indexedPaths;
        final boolean indexElements;
        boolean optional, nullable;
        String defaultText;
        Optional<DataValue> defaultValue = Optional.empty();

        Member(Field field, Type type, Codec<Object> codec) {
            this.field = field;
            this.type = type;
            this.codec = codec;
            var metadata = field.getAnnotation(StorageKey.class);
            identity = field.isAnnotationPresent(StorageIdentifier.class);
            secondary = field.isAnnotationPresent(StorageExtraIdentifier.class);
            optionalType = StorageTypeCodecs.optional(type);
            key = identity
                ? "_id"
                : metadata == null || metadata.key().isEmpty()
                    ? field.getName()
                    : metadata.key();
            optional = metadata != null && metadata.optional();
            indexed = metadata != null && metadata.indexed();
            unindexed = metadata != null && metadata.unindexed();
            uniquePolicy = metadata == null ? UniquePolicy.NONE : metadata.unique();
            indexedPaths = metadata == null ? List.of() : List.of(metadata.indexedPaths());
            indexElements = metadata != null && metadata.indexElements();
            defaultText = metadata == null ? "" : metadata.defaultValue();
            if (key.isBlank() || key.length() > 256 || (!identity && key.equals("_id"))) {
                throw invalid("Invalid persistent key: " + key);
            }
            if (identity
                && (secondary
                    || uniquePolicy != UniquePolicy.NONE
                    || !indexedPaths.isEmpty()
                    || indexElements
                    || optional
                    || optionalType
                    || !defaultText.isEmpty()
                    || unindexed
                    || metadata != null
                        && !metadata.key().isEmpty()
                        && !metadata.key().equals("_id"))) {
                throw invalid("Conflicting primary identity options: " + field.getName());
            }
            if (indexed && (unindexed || !indexedPaths.isEmpty() || indexElements)) {
                throw invalid("Conflicting index options: " + field.getName());
            }
        }

        void parameter(StorageKey key) {
            if (key == null) {
                return;
            }
            if (identity && (key.optional() || !key.defaultValue().isEmpty())) {
                throw invalid("Primary identity cannot have a constructor default");
            }
            optional |= key.optional();
            if (!key.defaultValue().isEmpty()) {
                if (!defaultText.isEmpty() && !defaultText.equals(key.defaultValue())) {
                    throw invalid("Conflicting field/constructor default for " + this.key);
                }
                defaultText = key.defaultValue();
            }
        }

        void finish(StorageMapper mapper) {
            if (mapper.legacyInput() && !identity) {
                optional = true;
            }
            nullable = optional && !field.getType().isPrimitive() && !optionalType;
            if (!defaultText.isEmpty()) {
                defaultValue = Optional.of(mapper.annotationDefault(type, codec, defaultText));
            } else if (optionalType && optional) {
                defaultValue = Optional.of(DataValue.nil());
            } else if (optional && field.getType().isPrimitive()) {
                if (!mapper.legacyInput()) {
                    throw invalid("Optional primitive requires default: " + key);
                }
                defaultValue = Optional.of(codec.encode(javaDefault(field.getType())));
            }
        }

        StorageField<Object> storageField() {
            var value = identity
                ? StorageField.id(codec)
                : new StorageField<>(
                    key,
                    codec,
                    !optional,
                    nullable,
                    false,
                    secondary,
                    defaultValue
                );
            if (uniquePolicy == UniquePolicy.EXACT) {
                value = value.unique();
            } else if (uniquePolicy == UniquePolicy.ALIAS) {
                value = value.uniqueAlias();
            }
            if (indexed) {
                value = value.indexed();
            } else if (unindexed) {
                value = value.unindexed();
            }
            for (String path : indexedPaths) {
                value = value.indexPath(path.split("\\.", -1));
            }
            if (indexElements) {
                value = value.indexElements();
            }
            return value;
        }

        Object read(Object value) {
            try {
                return field.get(value);
            } catch (IllegalAccessException e) {
                throw invalid("Cannot read " + key, e);
            }
        }

        void write(Object target, Object value) {
            try {
                field.set(target, value);
            } catch (IllegalAccessException | IllegalArgumentException e) {
                throw invalid("Cannot assign " + key, e);
            }
        }

        DataValue encode(Object entity) {
            Object value = read(entity);
            if (value == null) {
                if (nullable) {
                    return DataValue.nil();
                }
                throw invalid("Null required field: " + key);
            }
            return codec.encode(value);
        }

        Object decode(DataValue.ObjectValue object, boolean legacy) {
            var value = object.get(key);
            if (value.isPresent()) {
                if (value.get() == DataValue.nil()) {
                    if (legacy && defaultValue.isPresent() && !optionalType) {
                        return codec.decode(defaultValue.get());
                    }
                    if (nullable) {
                        return null;
                    }
                }
                return codec.decode(value.get());
            }
            if (defaultValue.isPresent()) {
                return codec.decode(defaultValue.get());
            }
            if (nullable) {
                return null;
            }
            throw invalid("Missing required field " + key);
        }
    }

    private final Class<?> raw;
    private final List<Member> members;
    private final Map<String, Member> byKey;
    private final Constructor<?> constructor;
    private final List<Member> args;
    private final List<Class<?>> argumentTypes;
    private final List<Member> remaining;
    private final boolean legacy;

    private ReflectiveObjectPlan(
        Class<?> raw,
        List<Member> members,
        Map<String, Member> byKey,
        Constructor<?> constructor,
        List<Member> args,
        List<Class<?>> types,
        List<Member> remaining,
        boolean legacy
    ) {
        this.raw = raw;
        this.members = List.copyOf(members);
        this.byKey = Map.copyOf(byKey);
        this.constructor = constructor;
        this.args = Collections.unmodifiableList(new ArrayList<>(args));
        this.argumentTypes = List.copyOf(types);
        this.remaining = List.copyOf(remaining);
        this.legacy = legacy;
    }

    List<Member> members() {
        return members;
    }

    @SuppressWarnings("unchecked")
    static ReflectiveObjectPlan build(
        Type type,
        StorageMapper mapper,
        Function<Type, Codec<?>> resolver
    ) {
        Class<?> raw = StorageTypes.raw(type);
        if (raw.isInterface() || Modifier.isAbstract(raw.getModifiers())) {
            throw invalid("Concrete model required");
        }
        record Layer(
            Class<?> raw,
            Map<TypeVariable<?>, Type> bindings
        ) {}
        var hierarchy = new ArrayList<Layer>();
        for (Type cursor = type; cursor != null;) {
            Class<?> level = StorageTypes.raw(cursor);
            if (level == Object.class || level == Record.class) {
                break;
            }
            var bindings = StorageTypes.bindings(cursor);
            hierarchy.add(new Layer(level, bindings));
            Type base = level.getGenericSuperclass();
            cursor = base == null ? null : StorageTypes.substitute(base, bindings);
        }
        var fields = new ArrayList<Member>();
        var byName = new HashMap<String, Member>();
        var byKey = new LinkedHashMap<String, Member>();
        for (var layer : hierarchy.reversed()) {
            for (var field : layer.raw.getDeclaredFields()) {
                int modifiers = field.getModifiers();
                if (Modifier.isStatic(modifiers)
                    || Modifier.isTransient(modifiers)
                    || field.isSynthetic()
                    || field.isAnnotationPresent(StorageIgnore.class)) {
                    continue;
                }
                if (!field.trySetAccessible()) {
                    throw invalid("Field is not accessible: " + field);
                }
                Type fieldType = StorageTypes.substitute(field.getGenericType(), layer.bindings);
                Codec<?> chosen;
                var adapter = field.getAnnotation(StorageAdapter.class);
                if (adapter != null) {
                    try {
                        var constructor = adapter.value().getDeclaredConstructor();
                        if (!constructor.trySetAccessible()) {
                            throw invalid("Adapter constructor inaccessible: " + field);
                        }
                        chosen = constructor.newInstance();
                    } catch (ReflectiveOperationException ex) {
                        throw invalid("Cannot initialize storage adapter: " + field, ex);
                    }
                } else {
                    chosen = resolver.apply(fieldType);
                }
                var member = new Member(field, fieldType, (Codec<Object>) chosen);
                if (byKey.putIfAbsent(member.key, member) != null
                    || byName.putIfAbsent(field.getName(), member) != null) {
                    throw invalid("Duplicate or hidden persistent field: " + field.getName());
                }
                fields.add(member);
            }
        }
        var annotated = Arrays.stream(raw.getDeclaredConstructors())
            .filter(c -> c.isAnnotationPresent(StorageConstructor.class))
            .toList();
        if (annotated.size() > 1) {
            throw invalid("Multiple storage constructors");
        }
        Constructor<?> chosen;
        try {
            if (raw.isRecord()) {
                chosen = raw.getDeclaredConstructor(
                    Arrays.stream(raw.getRecordComponents())
                        .map(RecordComponent::getType)
                        .toArray(Class<?>[]::new)
                );
            } else if (!annotated.isEmpty()) {
                chosen = annotated.getFirst();
            } else {
                chosen = raw.getDeclaredConstructor();
            }
        } catch (NoSuchMethodException e) {
            // AST-generated full constructor with parameters named by persistent members.
            var candidates = Arrays.stream(raw.getDeclaredConstructors())
                .filter(
                    c -> c.getParameterCount() == fields.size()
                        && Arrays.stream(c.getParameters())
                            .allMatch(
                                p -> p.isNamePresent()
                                    && byName
                                        .containsKey(
                                            p
                                                .getName()
                                        )
                            )
                )
                .toList();
            if (candidates.size() != 1) {
                throw invalid("Missing unambiguous storage constructor: " + raw.getName());
            }
            chosen = candidates.getFirst();
        }
        if (raw.isRecord() && !annotated.isEmpty() && !annotated.getFirst().equals(chosen)) {
            throw invalid("Record uses its canonical storage constructor");
        }
        if (!chosen.trySetAccessible()) {
            throw invalid("Constructor not accessible: " + raw.getName());
        }
        var args = new ArrayList<Member>();
        var types = new ArrayList<Class<?>>();
        var consumed = new HashSet<Member>();
        Map<TypeVariable<?>, Type> ownBindings = StorageTypes.bindings(type);
        int index = 0;
        for (var parameter : chosen.getParameters()) {
            var key = parameter.getAnnotation(StorageKey.class);
            Member member;
            if (raw.isRecord()) {
                member = byName.get(raw.getRecordComponents()[index].getName());
            } else if (parameter.isAnnotationPresent(StorageIdentifier.class)) {
                member = byKey.get("_id");
            } else if (key != null && !key.key().isEmpty()) {
                member = byKey.get(key.key());
            } else {
                member = byName.get(parameter.getName());
            }
            if (member == null) {
                if (!raw.isRecord()) {
                    throw invalid("Unmapped constructor parameter " + parameter.getName());
                }
            } else {
                Type paramType = StorageTypes.substitute(parameter.getParameterizedType(), ownBindings);
                if (!equivalent(paramType, member.type) || !consumed.add(member)) {
                    throw invalid("Incompatible constructor mapping: " + parameter.getName());
                }
                if (key != null && !key.key().isEmpty() && !key.key().equals(member.key)) {
                    throw invalid("Constructor key conflicts with field: " + member.key);
                }
                member.parameter(key);
            }
            args.add(member);
            types.add(parameter.getType());
            index++;
        }
        var remaining = fields.stream().filter(m -> !consumed.contains(m)).toList();
        for (var member : remaining) {
            if (Modifier.isFinal(member.field.getModifiers())) {
                throw invalid("Final field not mapped to constructor: " + member.field.getName());
            }
        }
        for (var member : fields) {
            member.finish(mapper);
        }
        return new ReflectiveObjectPlan(
            raw,
            fields,
            byKey,
            chosen,
            args,
            types,
            remaining,
            mapper.legacyInput()
        );
    }

    private static boolean equivalent(Type a, Type b) {
        if (a.equals(b)) {
            return true;
        }
        return a instanceof Class<?> ca
            && b instanceof Class<?> cb
            && StorageTypeCodecs.boxed(ca) == StorageTypeCodecs.boxed(cb);
    }

    Object construct(Function<Member, Object> values) {
        try {
            Object[] parameters = new Object[args.size()];
            for (int i = 0; i < args.size(); i++) {
                var member = args.get(i);
                parameters[i] = member == null ? javaDefault(argumentTypes.get(i)) : values.apply(member);
            }
            Object entity = constructor.newInstance(parameters);
            for (var member : remaining) {
                Object value = values.apply(member);
                if (value != UNSET) {
                    member.write(entity, value);
                }
            }
            return entity;
        } catch (InvocationTargetException e) {
            throw invalid("Storage constructor failed for " + raw.getName(), e.getCause());
        } catch (ReflectiveOperationException | IllegalArgumentException e) {
            throw invalid("Storage construction failed for " + raw.getName(), e);
        }
    }

    Codec<Object> codec() {
        return Codec.of(
            value -> {
                if (!raw.isInstance(value)) {
                    throw invalid("Expected " + raw.getName());
                }
                var output = new LinkedHashMap<String, DataValue>();
                for (var member : members) {
                    DataValue encoded = member.encode(value);
                    if (legacy
                        && encoded == DataValue.nil()
                        && member.defaultValue.isPresent()
                        && !member.optionalType) {
                        encoded = member.defaultValue.get();
                    }
                    output.put(member.key, encoded);
                }
                return DataValue.object(output);
            },
            value -> {
                if (!(value instanceof DataValue.ObjectValue object)) {
                    throw invalid("Expected object for " + raw.getName());
                }
                for (String key : object.values().keySet()) {
                    if (!byKey.containsKey(key)) {
                        throw invalid("Unknown field: " + key);
                    }
                }
                // Decode each value exactly once before invoking application constructors.
                var values = new IdentityHashMap<Member, Object>();
                for (var member : members) {
                    // In explicit legacy mode preserve mutable no-args field initializers when
                    // v3 left
                    // an ordinary field missing/null. Constructor-bound arguments still get
                    // their defaults.
                    if (legacy
                        && remaining.contains(member)
                        && member.defaultText.isEmpty()
                        && object.get(member.key).orElse(DataValue.nil()) == DataValue.nil()
                        && !member.optionalType) {
                        values.put(member, UNSET);
                    } else {
                        values.put(member, member.decode(object, legacy));
                    }
                }
                return construct(values::get);
            }
        );
    }

    private static Object javaDefault(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return (char) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0F;
        }
        if (type == double.class) {
            return 0D;
        }
        throw invalid("Unsupported primitive");
    }

    private static StorageException invalid(String message) {
        return new StorageException(StorageException.Code.CODEC, message);
    }

    private static StorageException invalid(String message, Throwable cause) {
        return new StorageException(StorageException.Code.CODEC, message, cause);
    }
}
