package me.blueslime.meteor.storage.codec;

import java.lang.reflect.*;

/** Capture a concrete generic type without erasing list/map/array member types. */
public abstract class StorageTypeRef<T> {
    private final Type type;

    protected StorageTypeRef() {
        if (!(getClass().getGenericSuperclass() instanceof ParameterizedType parameter)
            || parameter.getRawType() != StorageTypeRef.class) {
            throw new IllegalArgumentException("Use new StorageTypeRef<ConcreteType>() {}");
        }
        type = parameter.getActualTypeArguments()[0];
    }

    public final Type type() {
        return type;
    }
}
