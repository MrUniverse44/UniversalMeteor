package me.blueslime.meteor.core.api;

import java.util.Objects;

/** Immutable application/plugin identity. No globally shared platform or instance state. */
public record MeteorIdentity(
    NamespacedKey id,
    MeteorVersion version,
    String displayName
) {
    public MeteorIdentity {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(displayName, "displayName");
        if (displayName.isBlank()) {
            throw new IllegalArgumentException("displayName must not be blank");
        }
    }

    public static MeteorIdentity of(NamespacedKey id, MeteorVersion version) {
        return new MeteorIdentity(id, version, id.toString());
    }

    public static MeteorIdentity of(String id, String version) {
        return of(NamespacedKey.parse(id), MeteorVersion.parse(version));
    }
}
