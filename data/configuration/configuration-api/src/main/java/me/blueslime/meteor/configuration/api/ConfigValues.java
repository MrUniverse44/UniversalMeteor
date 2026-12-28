package me.blueslime.meteor.configuration.api;

import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;

/** Validated tree and typed values, decoded once. Custom codecs must produce immutable values. */
public final class ConfigValues {
    private final DataValue.ObjectValue document;
    private final Map<ConfigKey<?>, Object> values;

    ConfigValues(DataValue.ObjectValue document, Map<ConfigKey<?>, Object> values) {
        this.document = Objects.requireNonNull(document);
        this.values = Map.copyOf(values);
    }

    public DataValue.ObjectValue document() {
        return document;
    }

    @SuppressWarnings("unchecked")
    public <T> T get(ConfigKey<T> key) {
        Objects.requireNonNull(key);
        if (!values.containsKey(key)) {
            throw new IllegalArgumentException("Key is not part of this schema: " + key.path());
        }
        return (T) values.get(key);
    }
}
