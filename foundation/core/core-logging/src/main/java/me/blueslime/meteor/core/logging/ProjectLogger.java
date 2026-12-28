package me.blueslime.meteor.core.logging;

import java.util.Map;
import java.util.Objects;

/**
 * Convenience logger for migrating line-oriented plugins. Retains native Throwable and immutable
 * owner/context. Supplied prefixes are presentation text (ANSI/color handling belongs to the sink).
 */
public final class ProjectLogger {
    private final MeteorLogger logger;
    private final Map<LogLevel, String> prefixes;

    public ProjectLogger(MeteorLogger logger) {
        this(logger, Map.of());
    }

    public ProjectLogger(MeteorLogger logger, Map<LogLevel, String> prefixes) {
        this.logger = Objects.requireNonNull(logger);
        this.prefixes = Map.copyOf(prefixes);
    }

    public ProjectLogger module(String segment) {
        return new ProjectLogger(logger.child(segment), prefixes);
    }

    public ProjectLogger withPrefixes(Map<LogLevel, String> replacement) {
        return new ProjectLogger(logger, replacement);
    }

    public MeteorLogger structured() {
        return logger;
    }

    public void info(String... messages) {
        lines(LogLevel.INFO, null, messages);
    }

    public void warn(String... messages) {
        lines(LogLevel.WARN, null, messages);
    }

    public void debug(String... messages) {
        lines(LogLevel.DEBUG, null, messages);
    }

    public void error(String... messages) {
        lines(LogLevel.ERROR, null, messages);
    }

    public void error(Throwable cause, String... messages) {
        lines(LogLevel.ERROR, Objects.requireNonNull(cause), messages);
    }

    public void lines(LogLevel level, Throwable cause, String... messages) {
        if (!logger.isEnabled(level)) {
            return;
        }
        String prefix = prefixes.getOrDefault(level, "");
        for (var message : messages) {
            // Preserve trailing blank lines, and log one native event per line.
            String[] lines = Objects.requireNonNull(message).split("\\R", -1);
            for (String line : lines) {
                logger.log(level, prefix + line);
            }
        }
        if (cause != null) {
            logger.log(level, prefix + cause, cause);
        }
    }
}
