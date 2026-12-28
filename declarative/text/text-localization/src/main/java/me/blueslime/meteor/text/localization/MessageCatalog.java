package me.blueslime.meteor.text.localization;

import me.blueslime.meteor.text.compiler.TextCompiler;
import me.blueslime.meteor.expressions.api.ExpressionSchema;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Fully compile candidate catalog, then atomically replace. Exact locale -> language -> default.
 */
public final class MessageCatalog {
    public record Key(
        String id,
        ExpressionSchema schema,
        Set<String> placeholders
    ) {
        public Key {
            if (Objects.requireNonNull(id).isBlank()) {
                throw new IllegalArgumentException("Blank key");
            }
            Objects.requireNonNull(schema);
            placeholders = Set.copyOf(placeholders);
        }
    }

    /**
     * Immutable compiled catalog generation. Safe to retain even while another generation reloads.
     */
    public static final class View {
        private final Locale fallback;
        private final Map<String, Key> keys;
        private final Map<Locale, Map<String, TextCompiler.Template>> locales;

        private View(
            Locale fallback,
            Map<String, Key> keys,
            Map<Locale, Map<String, TextCompiler.Template>> locales
        ) {
            this.fallback = fallback;
            this.keys = keys;
            this.locales = locales;
        }

        public TextCompiler.Template template(Locale locale, Key key) {
            if (!key.equals(keys.get(key.id()))) {
                throw new IllegalArgumentException("Unregistered key");
            }
            for (Locale l : List.of(locale, Locale.forLanguageTag(locale.getLanguage()), fallback)) {
                var value = locales.getOrDefault(l, Map.of()).get(key.id());
                if (value != null) {
                    return value;
                }
            }
            throw new IllegalStateException("Catalog not loaded");
        }
    }

    private final Locale fallback;
    private final Map<String, Key> keys;
    private final AtomicReference<View> state;

    public MessageCatalog(Locale fallback, Collection<Key> keys) {
        this.fallback = Objects.requireNonNull(fallback);
        var map = new HashMap<String, Key>();
        for (var k : keys) {
            if (map.putIfAbsent(k.id(), k) != null) {
                throw new IllegalArgumentException("Duplicate key");
            }
        }
        this.keys = Map.copyOf(map);
        state = new AtomicReference<>(new View(fallback, this.keys, Map.of()));
    }

    public void reload(Map<Locale, Map<String, String>> sources) {
        var compiler = new TextCompiler();
        var candidate = new HashMap<Locale, Map<String, TextCompiler.Template>>();
        for (var locale : sources.entrySet()) {
            var messages = new HashMap<String, TextCompiler.Template>();
            for (var entry : locale.getValue().entrySet()) {
                var key = Objects.requireNonNull(
                    keys.get(entry.getKey()),
                    "Unknown message " + entry.getKey()
                );
                messages.put(
                    key.id(),
                    compiler.compile(entry.getValue(), key.schema(), key.placeholders())
                );
            }
            candidate.put(locale.getKey(), Map.copyOf(messages));
        }
        if (!candidate.getOrDefault(fallback, Map.of()).keySet().containsAll(keys.keySet())) {
            throw new IllegalArgumentException("Incomplete default locale");
        }
        state.set(new View(fallback, keys, Map.copyOf(candidate)));
    }

    /** Load format-neutral configuration shaped as locale -> message key -> string. */
    public void reload(me.blueslime.meteor.configuration.api.ConfigValues configuration) {
        var parsed = new HashMap<Locale, Map<String, String>>();
        for (var entry : configuration.document().values().entrySet()) {
            Locale locale = Locale.forLanguageTag(entry.getKey());
            if (locale.getLanguage().isBlank()
                || !(entry.getValue() instanceof me.blueslime.meteor.serialization.api.DataValue.ObjectValue object)) {
                throw new IllegalArgumentException("Invalid locale " + entry.getKey());
            }
            var strings = new HashMap<String, String>();
            for (var value : object.values().entrySet()) {
                if (!(value.getValue() instanceof me.blueslime.meteor.serialization.api.DataValue.StringValue string)) {
                    throw new IllegalArgumentException("Expected message text " + value.getKey());
                }
                strings.put(value.getKey(), string.value());
            }
            if (parsed.put(locale, strings) != null) {
                throw new IllegalArgumentException("Duplicate locale " + locale);
            }
        }
        reload(parsed);
    }

    public View snapshot() {
        return state.get();
    }

    public TextCompiler.Template template(Locale locale, Key key) {
        return snapshot().template(locale, key);
    }
}
