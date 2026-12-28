package me.blueslime.meteor.core.logging;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Immutable, explicit structured fields. Only strings are retained. No arbitrary module objects,
 * Class instances, MDC or ThreadLocal state.
 */
public record LogContext(
    Map<String, String> fields
) {
    private static final Pattern KEY = Pattern.compile("[a-zA-Z][a-zA-Z0-9_.-]*");
    private static final LogContext EMPTY = new LogContext(Map.of());
    public static final String OWNER_FIELD = "meteor.owner";

    public LogContext {
        Objects.requireNonNull(fields, "fields");
        var copy = new LinkedHashMap<String, String>();
        fields.forEach(
            (key, value) -> {
                Objects.requireNonNull(key, "field key");
                if (!KEY.matcher(key).matches() || OWNER_FIELD.equals(key)) {
                    throw new IllegalArgumentException(
                        "Invalid or reserved log context key: " + key
                    );
                }
                copy.put(key, Objects.requireNonNull(value, "field value"));
            }
        );
        fields = Collections.unmodifiableMap(copy);
    }

    public static LogContext empty() {
        return EMPTY;
    }

    public static LogContext of(String key, String value) {
        return EMPTY.with(key, value);
    }

    public LogContext with(String key, String value) {
        var next = new LinkedHashMap<>(fields);
        next.put(key, value);
        return new LogContext(next);
    }

    public LogContext with(String key, long value) {
        return with(key, Long.toString(value));
    }

    public LogContext with(String key, boolean value) {
        return with(key, Boolean.toString(value));
    }

    /** Added fields override earlier fields, without mutating either input. */
    public LogContext merge(LogContext additional) {
        Objects.requireNonNull(additional, "additional");
        if (additional.fields.isEmpty()) {
            return this;
        }
        if (fields.isEmpty()) {
            return additional;
        }
        var next = new LinkedHashMap<>(fields);
        next.putAll(additional.fields);
        return new LogContext(next);
    }
}
