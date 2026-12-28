package me.blueslime.meteor.core.logging;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Objects;

/**
 * One emitted message. The destination supplies its own timestamp and formatting. Cause is
 * preserved as the original Throwable. A retaining sink controls its lifetime.
 */
public record LogEntry(
    NamespacedKey owner,
    LogLevel level,
    LogContext context,
    String message,
    Throwable cause
) {
    public LogEntry {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(message, "message");
    }
}
