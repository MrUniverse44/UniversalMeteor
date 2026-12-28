package me.blueslime.meteor.platforms.api;

import me.blueslime.meteor.core.api.MeteorIdentity;
import java.util.Objects;

/** A host activation, not the identity of every plugin deployed on it. */
public record PlatformDescriptor(
    MeteorIdentity identity,
    PlatformType type,
    String implementation,
    String hostVersion
) {
    public PlatformDescriptor {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(type, "type");
        if (Objects.requireNonNull(implementation, "implementation").isBlank()
            || Objects.requireNonNull(hostVersion, "hostVersion").isBlank()) {
            throw new IllegalArgumentException("Blank host implementation/version");
        }
    }
}
