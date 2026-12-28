package me.blueslime.meteor.core.logging;

import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

/** java.util.logging adapter for platforms that expose JUL. */
public final class JulLogSink implements LogSink {
    private final Logger logger;

    public JulLogSink(Logger logger) {
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @Override
    public boolean isEnabled(LogLevel level) {
        return logger.isLoggable(nativeLevel(level));
    }

    @Override
    public void write(LogEntry entry) {
        var level = nativeLevel(entry.level());
        if (!logger.isLoggable(level)) {
            return;
        }
        // JUL has no native structured key/value API. Render deterministic, quoted context
        // (escaping controls in field values) while preserving the message and original cause.
        var text = new StringBuilder().append('[').append(entry.owner()).append(']');
        entry.context()
            .fields()
            .forEach(
                (key, value) -> {
                    text.append(' ').append(key).append('=');
                    appendQuoted(text, value);
                }
            );
        text.append(' ').append(entry.message());
        logger.log(level, text.toString(), entry.cause());
    }

    private static void appendQuoted(StringBuilder result, String value) {
        result.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
            case '\\' -> result.append("\\\\");
            case '"' -> result.append("\\\"");
            case '\n' -> result.append("\\n");
            case '\r' -> result.append("\\r");
            case '\t' -> result.append("\\t");
            default -> {
                if (Character.isISOControl(ch) || ch == '\u2028' || ch == '\u2029') {
                    result.append("\\u");
                    for (int shift = 12; shift >= 0; shift -= 4) {
                        result.append(Character.forDigit(ch >> shift & 15, 16));
                    }
                } else {
                    result.append(ch);
                }
            }
            }
        }
        result.append('"');
    }

    private static Level nativeLevel(LogLevel level) {
        return switch (level) {
        case TRACE -> Level.FINEST;
        case DEBUG -> Level.FINE;
        case INFO -> Level.INFO;
        case WARN -> Level.WARNING;
        case ERROR -> Level.SEVERE;
        };
    }
}
