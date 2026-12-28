package me.blueslime.meteor.configuration.api;

import java.time.Instant;
import java.util.Objects;

/** One coherent revision. Custom model and codec outputs must be immutable/thread-safe. */
public record ConfigurationSnapshot<T>(
    long revision,
    Instant loadedAt,
    ConfigValues values,
    T value
) {
    public ConfigurationSnapshot {
        if (revision < 1) {
            throw new IllegalArgumentException("Revision must be positive");
        }
        Objects.requireNonNull(loadedAt);
        Objects.requireNonNull(values);
        Objects.requireNonNull(value);
    }

    public <V> V get(ConfigKey<V> key) {
        return values.get(key);
    }
}
