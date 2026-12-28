package me.blueslime.meteor.platforms.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Objects;

/** Identity is both the namespaced identifier and the exact Java contract. */
public record CapabilityKey<T>(
    NamespacedKey id,
    Class<T> type
) {
    public CapabilityKey {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(type, "type");
        if (type.isPrimitive()) {
            throw new IllegalArgumentException("A capability requires a reference type");
        }
    }

    public static <T> CapabilityKey<T> of(String id, Class<T> type) {
        return new CapabilityKey<>(NamespacedKey.parse(id), type);
    }
}
