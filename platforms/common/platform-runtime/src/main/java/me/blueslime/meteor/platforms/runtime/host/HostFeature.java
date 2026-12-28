package me.blueslime.meteor.platforms.runtime.host;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.*;

/** Optional host feature. Factory returns a fresh session before admitting work. */
public record HostFeature(
    NamespacedKey id,
    Set<NamespacedKey> dependencies,
    Factory factory
) {
    @FunctionalInterface
    public interface Factory {
        Session create(HostContext context) throws Exception;
    }

    public interface Session extends AutoCloseable {
        default void start() throws Exception {}

        /** Seal/drain dependent work. Throw if physical retirement is unproven. Idempotent. */
        default void quiesce() throws Exception {}

        /** Release registrations/resources after all work drained. Idempotent. */
        @Override
        default void close() throws Exception {}
    }

    public HostFeature {
        Objects.requireNonNull(id);
        dependencies = Set.copyOf(dependencies);
        Objects.requireNonNull(factory);
        if (dependencies.contains(id)) {
            throw new IllegalArgumentException("Self dependency");
        }
    }

    public static HostFeature of(NamespacedKey id, Factory f, NamespacedKey... deps) {
        return new HostFeature(id, Set.of(deps), f);
    }
}
