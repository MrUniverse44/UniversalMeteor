package me.blueslime.meteor.storage.codec;

import java.lang.reflect.*;
import java.util.*;

/** Internal substitutions for concrete parameterized member types and inherited generic bases. */
final class StorageTypes {
    private StorageTypes() {}

    static Class<?> raw(Type type) {
        if (type instanceof Class<?> c) {
            return c;
        }
        if (type instanceof ParameterizedType p && p.getRawType() instanceof Class<?> c) {
            return c;
        }
        if (type instanceof GenericArrayType a) {
            return Array.newInstance(raw(a.getGenericComponentType()), 0).getClass();
        }
        throw new IllegalArgumentException("Expected concrete type: " + type.getTypeName());
    }

    static Type substitute(Type type, Map<TypeVariable<?>, Type> bindings) {
        if (type instanceof TypeVariable<?> variable) {
            var value = bindings.get(variable);
            if (value == null || value.equals(variable)) {
                throw new IllegalArgumentException("Unresolved generic type: " + variable);
            }
            return substitute(value, bindings);
        }
        if (type instanceof ParameterizedType p) {
            Type[] args = p.getActualTypeArguments(), mapped = new Type[args.length];
            for (int i = 0; i < args.length; i++) {
                mapped[i] = substitute(args[i], bindings);
            }
            return new Parameterized(p.getRawType(), p.getOwnerType(), mapped);
        }
        if (type instanceof GenericArrayType a) {
            Type component = substitute(a.getGenericComponentType(), bindings);
            if (component instanceof Class<?> c) {
                return Array.newInstance(c, 0).getClass();
            }
            return new GenericArray(component);
        }
        if (type instanceof WildcardType) {
            throw new IllegalArgumentException("Wildcard storage types require an explicit codec");
        }
        return type;
    }

    static Map<TypeVariable<?>, Type> bindings(Type type) {
        var raw = raw(type);
        var variables = raw.getTypeParameters();
        if (variables.length == 0) {
            return Map.of();
        }
        if (!(type instanceof ParameterizedType p)) {
            throw new IllegalArgumentException(
                "Raw generic object type requires a concrete StorageTypeRef"
            );
        }
        var args = p.getActualTypeArguments();
        var map = new HashMap<TypeVariable<?>, Type>();
        for (int i = 0; i < variables.length; i++) {
            map.put(variables[i], args[i]);
        }
        return map;
    }

    static Type component(Type array) {
        if (array instanceof Class<?> c && c.isArray()) {
            return c.getComponentType();
        }
        if (array instanceof GenericArrayType a) {
            return a.getGenericComponentType();
        }
        throw new IllegalArgumentException("Not an array");
    }

    private record GenericArray(
        Type getGenericComponentType
    ) implements GenericArrayType {
        @Override
        public boolean equals(Object other) {
            return other instanceof GenericArrayType a
                && getGenericComponentType.equals(a.getGenericComponentType());
        }

        @Override
        public int hashCode() {
            return getGenericComponentType.hashCode();
        }

        @Override
        public String getTypeName() {
            return getGenericComponentType.getTypeName() + "[]";
        }
    }

    private static final class Parameterized implements ParameterizedType {
        private final Type raw, owner;
        private final Type[] arguments;

        Parameterized(Type raw, Type owner, Type[] arguments) {
            this.raw = raw;
            this.owner = owner;
            this.arguments = arguments.clone();
        }

        @Override
        public Type[] getActualTypeArguments() {
            return arguments.clone();
        }

        @Override
        public Type getRawType() {
            return raw;
        }

        @Override
        public Type getOwnerType() {
            return owner;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof ParameterizedType p
                && raw.equals(p.getRawType())
                && Objects.equals(owner, p.getOwnerType())
                && Arrays.equals(arguments, p.getActualTypeArguments());
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(arguments) ^ Objects.hashCode(owner) ^ raw.hashCode();
        }

        @Override
        public String getTypeName() {
            return raw.getTypeName()
                + "<"
                + String.join(",", Arrays.stream(arguments).map(Type::getTypeName).toList())
                + ">";
        }
    }
}
