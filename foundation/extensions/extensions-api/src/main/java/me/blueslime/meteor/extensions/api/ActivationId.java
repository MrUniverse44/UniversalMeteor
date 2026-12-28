package me.blueslime.meteor.extensions.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Objects;
import java.util.UUID;

/** A runtime activation generation distinct from a stable module id and artifact version. */
public record ActivationId(
    NamespacedKey extension,
    UUID generation
) {
    public ActivationId {
        Objects.requireNonNull(extension);
        Objects.requireNonNull(generation);
    }

    public static ActivationId create(NamespacedKey extension) {
        return new ActivationId(extension, UUID.randomUUID());
    }
}
