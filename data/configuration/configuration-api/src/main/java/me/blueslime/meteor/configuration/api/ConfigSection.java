package me.blueslime.meteor.configuration.api;

import me.blueslime.meteor.serialization.api.Codec;
import me.blueslime.meteor.serialization.api.Codecs;
import me.blueslime.meteor.serialization.api.DataValue;
import me.blueslime.meteor.serialization.api.SerializationException;

import java.util.*;

/**
 * Lightweight, immutable view for dynamic plugin configurations. Defaults mean absent only: a
 * present malformed value is an error, not silently coerced or replaced.
 */
public record ConfigSection(
    DataValue.ObjectValue document
) {
    public ConfigSection {
        Objects.requireNonNull(document);
    }

    public static ConfigSection empty() {
        return new ConfigSection(DataValue.object());
    }

    public Optional<DataValue> find(ConfigPath path) {
        return ConfigTree.find(document, path);
    }

    public Optional<DataValue> find(String path) {
        return find(ConfigPath.parse(path));
    }

    public boolean contains(String path) {
        return find(path).isPresent();
    }

    public <T> Optional<T> get(ConfigPath path, Codec<T> codec) {
        Objects.requireNonNull(codec);
        return find(path)
            .map(
                value -> {
                    try {
                        return Objects.requireNonNull(codec.decode(value));
                    } catch (SerializationException ex) {
                        throw new ConfigurationValidationException(path, ex.getMessage());
                    }
                }
            );
    }

    public <T> T get(String path, Codec<T> codec, T fallback) {
        return get(ConfigPath.parse(path), codec).orElse(fallback);
    }

    public String string(String path, String fallback) {
        return get(path, Codecs.STRING, fallback);
    }

    public boolean bool(String path, boolean fallback) {
        return get(path, Codecs.BOOLEAN, fallback);
    }

    public int integer(String path, int fallback) {
        return get(path, Codecs.INT, fallback);
    }

    public long longValue(String path, long fallback) {
        return get(path, Codecs.LONG, fallback);
    }

    public double doubleValue(String path, double fallback) {
        return get(ConfigPath.parse(path), Codecs.DECIMAL)
            .map(
                n -> {
                    double value = n.doubleValue();
                    if (!Double.isFinite(value)) {
                        throw new ConfigurationValidationException(
                            ConfigPath.parse(path),
                            "Number exceeds double range"
                        );
                    }
                    return value;
                }
            )
            .orElse(fallback);
    }

    public <T> List<T> list(String path, Codec<T> codec) {
        return get(path, Codecs.list(codec), List.of());
    }

    public Optional<ConfigSection> section(String path) {
        var key = ConfigPath.parse(path);
        return find(key)
            .map(
                value -> {
                    if (value instanceof DataValue.ObjectValue object) {
                        return new ConfigSection(object);
                    }
                    throw new ConfigurationValidationException(
                        key,
                        "Expected an object section"
                    );
                }
            );
    }

    public Set<String> keys() {
        return document.values().keySet();
    }

    /** Deep keys retain literal dots as segments: do not round-trip via dotted strings. */
    public List<ConfigPath> paths() {
        var result = new ArrayList<ConfigPath>();
        collect(document, List.of(), result);
        return List.copyOf(result);
    }

    private static void collect(
        DataValue.ObjectValue object,
        List<String> parent,
        List<ConfigPath> result
    ) {
        object.values()
            .forEach(
                (name, value) -> {
                    var next = new ArrayList<>(parent);
                    next.add(name);
                    result.add(new ConfigPath(next));
                    if (value instanceof DataValue.ObjectValue child) {
                        collect(child, next, result);
                    }
                }
            );
    }

    public ConfigSection with(ConfigPath path, DataValue value) {
        return new ConfigSection(ConfigTree.set(document, path, value));
    }

    public ConfigSection with(String path, DataValue value) {
        return with(ConfigPath.parse(path), value);
    }

    public <T> ConfigSection with(String path, Codec<T> codec, T value) {
        return with(path, codec.encode(value));
    }

    public ConfigSection without(String path) {
        return new ConfigSection(ConfigTree.remove(document, ConfigPath.parse(path)));
    }

    public ConfigSection withSection(String path, ConfigSection section) {
        return with(path, section.document);
    }
}
