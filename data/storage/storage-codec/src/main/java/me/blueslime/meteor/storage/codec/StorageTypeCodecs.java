package me.blueslime.meteor.storage.codec;

import me.blueslime.meteor.serialization.api.Codec;
import java.lang.reflect.*;

/** Built-in and compound codecs, resolved in a fresh scoped mapper (no global type cache). */
public final class StorageTypeCodecs {
    private StorageTypeCodecs() {}

    public static <T> Codec<T> resolve(Type type) {
        return StorageMapper.standard().codec(type);
    }

    public static <T> Codec<T> resolve(StorageTypeRef<T> type) {
        return StorageMapper.standard().codec(type);
    }

    public static boolean optional(Type type) {
        return type instanceof ParameterizedType p && p.getRawType() == java.util.Optional.class;
    }

    public static Class<?> boxed(Class<?> type) {
        if (!type.isPrimitive()) {
            return type;
        }
        if (type == int.class) {
            return Integer.class;
        }
        if (type == long.class) {
            return Long.class;
        }
        if (type == boolean.class) {
            return Boolean.class;
        }
        if (type == double.class) {
            return Double.class;
        }
        if (type == float.class) {
            return Float.class;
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
        return Void.class;
    }
}
