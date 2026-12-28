package me.blueslime.meteor.container.api;

import java.util.Objects;

/**
 * Exact service identity: contract class (including its class loader) and case-sensitive
 * identifier. Null and empty identifiers denote the unnamed binding. No assignable-type scan is
 * performed.
 */
public record ServiceKey<T>(
    Class<T> type,
    String identifier
) {
    private static final ClassValue<ServiceKey<?>> UNNAMED = new ClassValue<>() {
        @Override
        protected ServiceKey<?> computeValue(Class<?> type) {
            return new ServiceKey<>(type, "");
        }
    };

    public ServiceKey {
        Objects.requireNonNull(type, "type");
        if (type == void.class || type == Void.class) {
            throw new IllegalArgumentException("A void type is not a service contract");
        }
        identifier = Objects.requireNonNullElse(identifier, "");
    }

    @SuppressWarnings("unchecked")
    public static <T> ServiceKey<T> of(Class<T> type) {
        return (ServiceKey<T>) UNNAMED.get(Objects.requireNonNull(type, "type"));
    }

    public static <T> ServiceKey<T> of(Class<T> type, String identifier) {
        return identifier == null || identifier.isEmpty()
            ? of(type)
            : new ServiceKey<>(type, identifier);
    }

    public boolean named() {
        return !identifier.isEmpty();
    }

    /**
     * Primitive Class tokens are supported for legacy annotated fields. Stored values are boxed.
     */
    @SuppressWarnings("unchecked")
    public T cast(Object value) {
        Objects.requireNonNull(value, "service value");
        Class<?> contract = type.isPrimitive() ? boxed(type) : type;
        return (T) contract.cast(value);
    }

    private static Class<?> boxed(Class<?> type) {
        if (type == boolean.class) {
            return Boolean.class;
        }
        if (type == byte.class) {
            return Byte.class;
        }
        if (type == short.class) {
            return Short.class;
        }
        if (type == char.class) {
            return Character.class;
        }
        if (type == int.class) {
            return Integer.class;
        }
        if (type == long.class) {
            return Long.class;
        }
        if (type == float.class) {
            return Float.class;
        }
        if (type == double.class) {
            return Double.class;
        }
        throw new IllegalArgumentException("Unsupported primitive " + type);
    }

    @Override
    public String toString() {
        return type.getTypeName() + (named() ? " [" + identifier + "]" : "");
    }
}
