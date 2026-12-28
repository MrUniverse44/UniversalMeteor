package me.blueslime.meteor.utilities.text;

import java.util.*;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Legacy literal replacements. The provided Bukkit overload is optional and runs on caller's native
 * lane.
 */
@Deprecated
public class TextReplacer {
    public static final TextReplacer EMPTY = new TextReplacer(true);
    private final Map<String, String> replacements;

    private TextReplacer() {
        this(false);
    }

    protected TextReplacer(boolean empty) {
        replacements = empty ? Map.of() : new LinkedHashMap<>();
    }

    private TextReplacer(Map<String, String> copy) {
        replacements = new LinkedHashMap<>(copy);
    }

    public TextReplacer replace(String key, String value) {
        replacements.put(Objects.requireNonNull(key), Objects.requireNonNull(value));
        return this;
    }

    public TextReplacer addReplacements(Map<String, String> values) {
        values.forEach(this::replace);
        return this;
    }

    public TextReplacer addReplacements(TextReplacer value) {
        return addReplacements(value.replacements);
    }

    public TextReplacer replace(String key, int value) {
        return replace(key, Integer.toString(value));
    }

    public TextReplacer replace(String key, float value) {
        return replace(key, Float.toString(value));
    }

    public TextReplacer replace(String key, double value) {
        return replace(key, Double.toString(value));
    }

    public TextReplacer replace(
        String key,
        ConfigurationSection configuration,
        String path,
        Object def
    ) {
        Object value = configuration.get(path, def);
        return replace(
            key,
            value == null
                ? ""
                : value instanceof List<?> list
                    ? String.join(", ", list.stream().map(String::valueOf).toList())
                    : String.valueOf(value)
        );
    }

    public TextReplacer replace(String key, ConfigurationSection configuration, String path) {
        return replace(key, configuration, path, null);
    }

    /** Insertion-order deterministic. V3 HashMap overlapping key order was unspecified. */
    public String apply(String text) {
        for (var entry : replacements.entrySet()) {
            text = text.replace(entry.getKey(), entry.getValue());
        }
        return text;
    }

    public List<String> applyAll(List<String> values) {
        values.replaceAll(this::apply);
        return values;
    }

    public static TextReplacer builder() {
        return new TextReplacer();
    }

    public TextReplacer copy() {
        return new TextReplacer(replacements);
    }
}
