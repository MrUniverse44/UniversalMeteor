package me.blueslime.meteor.standalone.core;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.*;

/** One host feature. Factory creates a fresh activation per host without admitting work. */
public record StandaloneFeature(
    NamespacedKey id,
    Set<NamespacedKey> dependencies,
    Factory factory
) {
    @FunctionalInterface
    public interface Factory {
        Session create(StandaloneContext context) throws Exception;
    }

    public interface Session extends AutoCloseable {
        default void start() throws Exception {}

        /** Seal/drain owned work. Must be idempotent. Throw on unproven retirement. */
        default void quiesce() throws Exception {}

        /**
         * Release registrations/resources after quiescence. Must be idempotent. No new async work.
         */
        @Override
        default void close() throws Exception {}
    }

    public StandaloneFeature {
        Objects.requireNonNull(id);
        dependencies = Set.copyOf(dependencies);
        Objects.requireNonNull(factory);
        if (dependencies.contains(id)) {
            throw new IllegalArgumentException("Feature depends on itself: " + id);
        }
    }

    public static StandaloneFeature of(
        NamespacedKey id,
        Factory factory,
        NamespacedKey... dependencies
    ) {
        return new StandaloneFeature(id, Set.of(dependencies), factory);
    }
}
