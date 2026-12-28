package me.blueslime.meteor.core.logging;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Immutable contextual logger. Use Supplier overloads for expensive messages. The sink is borrowed,
 * and no context is installed in any thread.
 */
public final class MeteorLogger {
    private final NamespacedKey owner;
    private final LogContext context;
    private final LogSink sink;

    public MeteorLogger(NamespacedKey owner, LogSink sink) {
        this(owner, LogContext.empty(), sink);
    }

    private MeteorLogger(NamespacedKey owner, LogContext context, LogSink sink) {
        this.owner = Objects.requireNonNull(owner, "owner");
        this.context = Objects.requireNonNull(context, "context");
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    public static MeteorLogger slf4j(NamespacedKey owner, org.slf4j.Logger logger) {
        return new MeteorLogger(owner, new Slf4jLogSink(logger));
    }

    public static MeteorLogger jul(NamespacedKey owner, java.util.logging.Logger logger) {
        return new MeteorLogger(owner, new JulLogSink(logger));
    }

    public NamespacedKey owner() {
        return owner;
    }

    public LogContext context() {
        return context;
    }

    public MeteorLogger child(String segment) {
        return new MeteorLogger(owner.child(segment), context, sink);
    }

    public MeteorLogger with(LogContext additional) {
        return new MeteorLogger(owner, context.merge(additional), sink);
    }

    public MeteorLogger with(String key, String value) {
        return with(LogContext.of(key, value));
    }

    public MeteorLogger with(String key, long value) {
        return with(key, Long.toString(value));
    }

    public MeteorLogger with(String key, boolean value) {
        return with(key, Boolean.toString(value));
    }

    public boolean isEnabled(LogLevel level) {
        return sink.isEnabled(Objects.requireNonNull(level, "level"));
    }

    public void log(LogLevel level, String message) {
        log(level, message, null);
    }

    public void log(LogLevel level, String message, Throwable cause) {
        Objects.requireNonNull(message, "message");
        if (isEnabled(level)) {
            sink.write(new LogEntry(owner, level, context, message, cause));
        }
    }

    public void log(LogLevel level, Supplier<String> message) {
        log(level, message, null);
    }

    public void log(LogLevel level, Supplier<String> message, Throwable cause) {
        Objects.requireNonNull(message, "message");
        if (isEnabled(level)) {
            sink.write(new LogEntry(owner, level, context, message.get(), cause));
        }
    }

    public void trace(String message) {
        log(LogLevel.TRACE, message);
    }

    public void trace(Supplier<String> message) {
        log(LogLevel.TRACE, message);
    }

    public void debug(String message) {
        log(LogLevel.DEBUG, message);
    }

    public void debug(Supplier<String> message) {
        log(LogLevel.DEBUG, message);
    }

    public void info(String message) {
        log(LogLevel.INFO, message);
    }

    public void info(Supplier<String> message) {
        log(LogLevel.INFO, message);
    }

    public void warn(String message) {
        log(LogLevel.WARN, message);
    }

    public void warn(Supplier<String> message) {
        log(LogLevel.WARN, message);
    }

    public void warn(String message, Throwable cause) {
        log(LogLevel.WARN, message, cause);
    }

    public void error(String message) {
        log(LogLevel.ERROR, message);
    }

    public void error(Supplier<String> message) {
        log(LogLevel.ERROR, message);
    }

    public void error(String message, Throwable cause) {
        log(LogLevel.ERROR, message, cause);
    }
}
