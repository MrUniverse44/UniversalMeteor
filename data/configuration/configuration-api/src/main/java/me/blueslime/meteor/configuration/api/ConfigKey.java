package me.blueslime.meteor.configuration.api;

import me.blueslime.meteor.serialization.api.*;
import java.util.*;
import java.util.function.Predicate;

/**
 * A typed key token. Identity is intentional. Use the same declared key when reading a snapshot.
 */
public final class ConfigKey<T> {
    record Constraint<T>(
        Predicate<? super T> predicate,
        String message
    ) {}

    private final ConfigPath path;
    private final Codec<T> codec;
    private final Optional<DataValue> defaultValue;
    private final List<Constraint<T>> constraints;

    private ConfigKey(
        ConfigPath path,
        Codec<T> codec,
        Optional<DataValue> defaultValue,
        List<Constraint<T>> constraints
    ) {
        this.path = Objects.requireNonNull(path);
        this.codec = Objects.requireNonNull(codec);
        this.defaultValue = Objects.requireNonNull(defaultValue);
        this.constraints = List.copyOf(constraints);
    }

    public static <T> ConfigKey<T> required(ConfigPath path, Codec<T> codec) {
        return new ConfigKey<>(path, codec, Optional.empty(), List.of());
    }

    public static <T> ConfigKey<T> required(String path, Codec<T> codec) {
        return required(ConfigPath.parse(path), codec);
    }

    public static <T> ConfigKey<T> defaulted(ConfigPath path, Codec<T> codec, T value) {
        return new ConfigKey<>(path, codec, Optional.of(codec.encode(value)), List.of());
    }

    public static <T> ConfigKey<T> defaulted(String path, Codec<T> codec, T value) {
        return defaulted(ConfigPath.parse(path), codec, value);
    }

    /** Returns a new token. Constraints run during candidate validation, never during get(). */
    public ConfigKey<T> check(Predicate<? super T> predicate, String message) {
        var next = new ArrayList<>(constraints);
        next.add(
            new Constraint<>(
                Objects.requireNonNull(predicate),
                Objects.requireNonNull(message)
            )
        );
        return new ConfigKey<>(path, codec, defaultValue, next);
    }

    public ConfigPath path() {
        return path;
    }

    public Codec<T> codec() {
        return codec;
    }

    public Optional<DataValue> defaultValue() {
        return defaultValue;
    }

    T decode(DataValue data, List<ConfigurationIssue> issues) {
        T value;
        try {
            value = Objects.requireNonNull(codec.decode(data));
        } catch (SerializationException ex) {
            issues.add(ConfigurationIssue.at(path, "Invalid value: " + ex.getMessage()));
            return null;
        } catch (RuntimeException ex) {
            issues.add(
                ConfigurationIssue.at(
                    path,
                    "Codec failed (" + ex.getClass().getSimpleName() + ")"
                )
            );
            return null;
        }
        for (var constraint : constraints) {
            try {
                if (!constraint.predicate().test(value)) {
                    issues.add(ConfigurationIssue.at(path, constraint.message()));
                }
            } catch (RuntimeException ex) {
                issues.add(
                    ConfigurationIssue.at(
                        path,
                        "Validation failed (" + ex.getClass().getSimpleName() + ")"
                    )
                );
            }
        }
        return value;
    }
}
