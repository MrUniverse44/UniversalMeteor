package me.blueslime.meteor.configuration.api;

import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;

/** Immutable schema. Unknown fields are retained by default for forward compatibility. */
public final class ConfigurationSchema {
    public enum UnknownKeys {
        PRESERVE,
        REJECT
    }

    private final List<ConfigKey<?>> keys;
    private final UnknownKeys unknownKeys;

    private ConfigurationSchema(List<ConfigKey<?>> keys, UnknownKeys policy) {
        this.keys = List.copyOf(keys);
        this.unknownKeys = Objects.requireNonNull(policy);
        for (int i = 0; i < this.keys.size(); i++) {
            var key = this.keys.get(i);
            for (int j = 0; j < i; j++) {
                var other = this.keys.get(j);
                if (key.path().contains(other.path()) || other.path().contains(key.path())) {
                    throw new IllegalArgumentException(
                        "Duplicate or overlapping schema paths: "
                            + key.path()
                            + ", "
                            + other.path()
                    );
                }
            }
            if (key.defaultValue().isPresent()) {
                var issues = new ArrayList<ConfigurationIssue>();
                key.decode(key.defaultValue().orElseThrow(), issues);
                if (!issues.isEmpty()) {
                    throw new ConfigurationValidationException(issues);
                }
            }
        }
    }

    public static ConfigurationSchema of(ConfigKey<?>... keys) {
        return new ConfigurationSchema(List.of(keys), UnknownKeys.PRESERVE);
    }

    public static ConfigurationSchema of(UnknownKeys policy, ConfigKey<?>... keys) {
        return new ConfigurationSchema(List.of(keys), policy);
    }

    public List<ConfigKey<?>> keys() {
        return keys;
    }

    /**
     * Validates input values against the declared keys and unknown-key policy.
     */
    public ConfigValues validate(DataValue.ObjectValue input) {
        var issues = new ArrayList<ConfigurationIssue>();
        var values = new LinkedHashMap<ConfigKey<?>, Object>();
        DataValue.ObjectValue effective = Objects.requireNonNull(input);
        for (var key : keys) {
            try {
                var found = ConfigTree.find(effective, key.path());
                if (found.isEmpty()) {
                    if (key.defaultValue().isEmpty()) {
                        issues.add(ConfigurationIssue.at(key.path(), "Required value is missing"));
                        continue;
                    }
                    found = key.defaultValue();
                    effective = ConfigTree.set(effective, key.path(), found.orElseThrow());
                }
                Object value = key.decode(found.orElseThrow(), issues);
                if (value != null) {
                    values.put(key, value);
                }
            } catch (ConfigurationValidationException ex) {
                issues.addAll(ex.issues());
            }
        }
        if (unknownKeys == UnknownKeys.REJECT) {
            checkUnknown(input, List.of(), issues);
        }
        if (!issues.isEmpty()) {
            throw new ConfigurationValidationException(issues);
        }
        return new ConfigValues(effective, values);
    }

    private void checkUnknown(
        DataValue.ObjectValue object,
        List<String> parent,
        List<ConfigurationIssue> issues
    ) {
        for (var entry : object.values().entrySet()) {
            var segments = new ArrayList<>(parent);
            segments.add(entry.getKey());
            if (entry.getKey().isEmpty() || segments.size() > 128) {
                issues.add(
                    new ConfigurationIssue(
                        "$",
                        "Unsupported empty or excessively deep schema key"
                    )
                );
                continue;
            }
            var path = new ConfigPath(segments);
            if (keys.stream().anyMatch(key -> key.path().equals(path))) {
                continue;
            }
            if (keys.stream().noneMatch(key -> path.contains(key.path()))) {
                issues.add(ConfigurationIssue.at(path, "Unknown configuration key"));
            } else if (entry.getValue() instanceof DataValue.ObjectValue child) {
                checkUnknown(child, segments, issues);
            }
        }
    }
}
