package me.blueslime.meteor.commands.annotations;

import me.blueslime.meteor.commands.api.*;
import java.util.*;

/**
 * Immutable command-class binding registry. Assemble per application/extension. No global registry.
 */
public final class ArgumentRegistry {
    @FunctionalInterface
    public interface Provider {
        List<ArgumentSuggestion> suggest(
            CommandSource source,
            ArgumentValues parsed,
            String prefix
        );
    }

    private record Entry(
        Class<?> valueType,
        ArgumentType<?> parser
    ) {}

    private final Map<Class<?>, ArgumentType<?>> types;
    private final Map<String, Entry> named;
    private final Map<String, Provider> suggestions;

    private ArgumentRegistry(Builder b) {
        types = Map.copyOf(b.types);
        named = Map.copyOf(b.named);
        suggestions = Map.copyOf(b.suggestions);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static ArgumentRegistry standard() {
        return builder().build();
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    public <T> ArgumentType<T> type(Class<T> javaType, String key) {
        Objects.requireNonNull(javaType);
        Class<?> boxed = box(javaType);
        if (key != null) {
            var entry = named.get(key);
            if (entry == null || entry.valueType() != boxed) {
                throw new IllegalArgumentException(
                    "Unknown or incompatible named argument type: " + key
                );
            }
            return (ArgumentType<T>) entry.parser();
        }
        var registered = types.get(boxed);
        if (registered != null) {
            return (ArgumentType<T>) registered;
        }
        if (boxed.isEnum()) {
            return (ArgumentType<T>) ArgumentTypes.enumeration((Class<? extends Enum>) boxed);
        }
        throw new IllegalArgumentException("Unregistered argument type: " + boxed.getName());
    }

    public Provider provider(String key) {
        return Objects.requireNonNull(suggestions.get(key), "Unknown suggestion key: " + key);
    }

    public static Class<?> box(Class<?> type) {
        if (type == boolean.class) {
            return Boolean.class;
        }
        if (type == int.class) {
            return Integer.class;
        }
        if (type == long.class) {
            return Long.class;
        }
        if (type == double.class) {
            return Double.class;
        }
        if (type == float.class) {
            return Float.class;
        }
        return type;
    }

    public static final class Builder {
        private final Map<Class<?>, ArgumentType<?>> types = new HashMap<>();
        private final Map<String, Entry> named = new HashMap<>();
        private final Map<String, Provider> suggestions = new HashMap<>();

        private Builder() {
            types.put(String.class, ArgumentTypes.STRING);
            types.put(UUID.class, ArgumentTypes.UUID_TYPE);
            types.put(Boolean.class, ArgumentTypes.BOOLEAN);
            types.put(Integer.class, ArgumentTypes.integer(Integer.MIN_VALUE, Integer.MAX_VALUE));
            types.put(Long.class, ArgumentTypes.longInteger(Long.MIN_VALUE, Long.MAX_VALUE));
            types.put(Float.class, ArgumentTypes.floating(-Float.MAX_VALUE, Float.MAX_VALUE));
            types.put(Double.class, ArgumentTypes.decimal(-Double.MAX_VALUE, Double.MAX_VALUE));
        }

        public <T> Builder type(Class<T> javaType, ArgumentType<T> type) {
            if (types.putIfAbsent(
                box(Objects.requireNonNull(javaType)),
                Objects.requireNonNull(type)
            ) != null) {
                throw new IllegalArgumentException(
                    "Argument type already defined: " + javaType.getName()
                );
            }
            return this;
        }

        public <T> Builder named(String id, Class<T> javaType, ArgumentType<T> type) {
            requireId(id);
            if (named.putIfAbsent(
                id,
                new Entry(
                    box(Objects.requireNonNull(javaType)),
                    Objects.requireNonNull(type)
                )
            ) != null) {
                throw new IllegalArgumentException("Duplicate named type: " + id);
            }
            return this;
        }

        public Builder suggestions(String id, Provider provider) {
            requireId(id);
            if (suggestions.putIfAbsent(id, Objects.requireNonNull(provider)) != null) {
                throw new IllegalArgumentException("Duplicate suggestions: " + id);
            }
            return this;
        }

        private static void requireId(String id) {
            if (Objects.requireNonNull(id).isBlank() || id.length() > 128) {
                throw new IllegalArgumentException("Invalid registry key");
            }
        }

        public ArgumentRegistry build() {
            return new ArgumentRegistry(this);
        }
    }
}
