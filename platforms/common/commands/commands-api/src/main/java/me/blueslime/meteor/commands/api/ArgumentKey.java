package me.blueslime.meteor.commands.api;

import java.util.Objects;
import java.util.regex.Pattern;

/** Type-safe field identity. Names are unique within an endpoint. */
public record ArgumentKey<T>(
    String name,
    Class<T> type
) {
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_-]{0,63}");

    public ArgumentKey {
        Objects.requireNonNull(name);
        Objects.requireNonNull(type);
        if (!NAME.matcher(name).matches() || type.isPrimitive()) {
            throw new IllegalArgumentException("Invalid argument key: " + name);
        }
    }

    public static <T> ArgumentKey<T> of(String name, Class<T> type) {
        return new ArgumentKey<>(name, type);
    }
}
