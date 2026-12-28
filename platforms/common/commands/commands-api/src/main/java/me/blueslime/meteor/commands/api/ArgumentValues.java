package me.blueslime.meteor.commands.api;

import java.util.*;

/** Read-only typed values. Absent optional arguments are not silently converted to null. */
public final class ArgumentValues {
    private final Map<ArgumentKey<?>, Object> values;

    private ArgumentValues(Map<ArgumentKey<?>, Object> values) {
        this.values = Map.copyOf(values);
    }

    public static ArgumentValues empty() {
        return new ArgumentValues(Map.of());
    }

    public static ArgumentValues of(Map<ArgumentKey<?>, ?> input) {
        var copy = new LinkedHashMap<ArgumentKey<?>, Object>();
        input.forEach(
            (key, value) -> copy.put(key, key.type().cast(Objects.requireNonNull(value)))
        );
        return new ArgumentValues(copy);
    }

    public Set<ArgumentKey<?>> keys() {
        return values.keySet();
    }

    public <T> Optional<T> find(ArgumentKey<T> key) {
        return Optional.ofNullable(key.type().cast(values.get(key)));
    }

    public <T> T require(ArgumentKey<T> key) {
        return find(key)
            .orElseThrow(() -> new NoSuchElementException("Missing argument: " + key.name()));
    }
}
