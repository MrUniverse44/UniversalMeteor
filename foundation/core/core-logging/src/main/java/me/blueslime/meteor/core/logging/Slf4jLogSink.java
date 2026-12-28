package me.blueslime.meteor.core.logging;

import org.slf4j.Logger;
import org.slf4j.event.Level;
import java.util.Objects;

/** SLF4J 2 fluent API. Never installs a provider and never touches MDC. */
public final class Slf4jLogSink implements LogSink {
    private final Logger logger;

    public Slf4jLogSink(Logger logger) {
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @Override
    public boolean isEnabled(LogLevel level) {
        return logger.isEnabledForLevel(nativeLevel(level));
    }

    @Override
    public void write(LogEntry entry) {
        var event = logger.atLevel(nativeLevel(entry.level()));
        event.addKeyValue(LogContext.OWNER_FIELD, entry.owner().toString());
        entry.context().fields().forEach(event::addKeyValue);
        if (entry.cause() != null) {
            event.setCause(entry.cause());
        }
        event.log(entry.message());
    }

    private static Level nativeLevel(LogLevel level) {
        return switch (level) {
        case TRACE -> Level.TRACE;
        case DEBUG -> Level.DEBUG;
        case INFO -> Level.INFO;
        case WARN -> Level.WARN;
        case ERROR -> Level.ERROR;
        };
    }
}
