package me.blueslime.meteor.configuration.api;

import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;

/** Immutable object path operations. A scalar/null ancestor is an error, not a missing branch. */
public final class ConfigTree {
    private ConfigTree() {}

    public static Optional<DataValue> find(DataValue.ObjectValue root, ConfigPath path) {
        Objects.requireNonNull(root);
        Objects.requireNonNull(path);
        DataValue current = root;
        for (var segment : path.segments()) {
            if (!(current instanceof DataValue.ObjectValue object)) {
                throw new ConfigurationValidationException(
                    path,
                    "Expected an object at an ancestor"
                );
            }
            current = object.values().get(segment);
            if (current == null) {
                return Optional.empty();
            }
        }
        return Optional.of(current);
    }

    public static DataValue.ObjectValue set(
        DataValue.ObjectValue root,
        ConfigPath path,
        DataValue value
    ) {
        Objects.requireNonNull(root);
        Objects.requireNonNull(path);
        Objects.requireNonNull(value);
        return set(root, path, value, 0);
    }

    private static DataValue.ObjectValue set(
        DataValue.ObjectValue root,
        ConfigPath path,
        DataValue value,
        int index
    ) {
        String segment = path.segments().get(index);
        if (index == path.segments().size() - 1) {
            return root.with(segment, value);
        }
        var child = root.values().get(segment);
        if (child == null) {
            child = DataValue.object();
        }
        if (!(child instanceof DataValue.ObjectValue object)) {
            throw new ConfigurationValidationException(path, "Expected an object at an ancestor");
        }
        return root.with(segment, set(object, path, value, index + 1));
    }

    /** A missing key is unchanged. Scalar ancestors are not silently converted. */
    public static DataValue.ObjectValue remove(DataValue.ObjectValue root, ConfigPath path) {
        Objects.requireNonNull(root);
        Objects.requireNonNull(path);
        return remove(root, path, 0);
    }

    private static DataValue.ObjectValue remove(
        DataValue.ObjectValue root,
        ConfigPath path,
        int index
    ) {
        String segment = path.segments().get(index);
        var child = root.values().get(segment);
        if (child == null) {
            return root;
        }
        if (index == path.segments().size() - 1) {
            var copy = new LinkedHashMap<>(root.values());
            copy.remove(segment);
            return DataValue.object(copy);
        }
        if (!(child instanceof DataValue.ObjectValue object)) {
            throw new ConfigurationValidationException(path, "Expected an object at an ancestor");
        }
        var result = remove(object, path, index + 1);
        return result == object ? root : root.with(segment, result);
    }
}
