package me.blueslime.meteor.bukkit.gameplay.config;

import me.blueslime.meteor.serialization.api.DataValue;
import me.blueslime.meteor.serialization.api.DataValue.*;
import java.util.*;

/** Strict structural reader. Error paths point at the unsupported or mistyped source property. */
record ConfigNode(
    String path,
    ObjectValue object
) {
    static ConfigNode of(String path, DataValue value) {
        if (value instanceof ObjectValue o) {
            return new ConfigNode(path, o);
        }
        throw invalid(path, "Expected mapping");
    }

    static IllegalArgumentException invalid(String path, String message) {
        return new IllegalArgumentException(path + ": " + message);
    }

    IllegalArgumentException fail(String message) {
        return invalid(path, message);
    }

    boolean has(String key) {
        return object.values().containsKey(key);
    }

    void only(String... accepted) {
        var allowed = Set.of(accepted);
        for (var key : object.values().keySet()) {
            if (!allowed.contains(key)) {
                throw invalid(path + "." + key, "Unsupported field");
            }
        }
    }

    ConfigNode child(String key) {
        return has(key)
            ? of(path + "." + key, object.values().get(key))
            : new ConfigNode(path + "." + key, new ObjectValue(Map.of()));
    }

    Set<String> keys() {
        return object.values().keySet();
    }

    String text(String key, String fallback) {
        if (!has(key)) {
            return fallback;
        }
        if (object.values().get(key) instanceof StringValue s) {
            return s.value();
        }
        throw invalid(path + "." + key, "Expected string");
    }

    int integer(String key, int fallback) {
        if (!has(key)) {
            return fallback;
        }
        if (object.values().get(key) instanceof NumberValue n) {
            try {
                return n.value().intValueExact();
            } catch (ArithmeticException ignored) {}
        }
        throw invalid(path + "." + key, "Expected exact integer");
    }

    boolean bool(String key, boolean fallback) {
        if (!has(key)) {
            return fallback;
        }
        if (object.values().get(key) instanceof BooleanValue b) {
            return b.value();
        }
        throw invalid(path + "." + key, "Expected boolean");
    }

    List<String> strings(String key) {
        if (!has(key)) {
            return List.of();
        }
        if (object.values().get(key) instanceof ArrayValue array) {
            var list = new ArrayList<String>();
            for (var v : array.values()) {
                if (v instanceof StringValue s) {
                    list.add(s.value());
                } else {
                    throw invalid(path + "." + key, "Expected string array");
                }
            }
            return List.copyOf(list);
        }
        throw invalid(path + "." + key, "Expected string array");
    }

    List<Integer> integers(String key) {
        if (!has(key)) {
            return List.of();
        }
        if (object.values().get(key) instanceof ArrayValue array) {
            var list = new ArrayList<Integer>();
            for (var v : array.values()) {
                if (v instanceof NumberValue n) {
                    try {
                        list.add(n.value().intValueExact());
                    } catch (ArithmeticException e) {
                        throw invalid(path + "." + key, "Expected integer array");
                    }
                } else {
                    throw invalid(path + "." + key, "Expected integer array");
                }
            }
            return List.copyOf(list);
        }
        throw invalid(path + "." + key, "Expected integer array");
    }
}
