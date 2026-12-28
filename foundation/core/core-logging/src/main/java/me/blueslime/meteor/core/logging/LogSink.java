package me.blueslime.meteor.core.logging;

/**
 * Synchronous destination contract. Implementations used across threads must be thread-safe. No
 * global logger registry, async buffer or logging backend is installed by Meteor.
 */
public interface LogSink {
    boolean isEnabled(LogLevel level);

    void write(LogEntry entry);

    static LogSink disabled() {
        return Disabled.INSTANCE;
    }

    enum Disabled implements LogSink {
        INSTANCE;

        @Override
        public boolean isEnabled(LogLevel level) {
            return false;
        }

        @Override
        public void write(LogEntry entry) {}
    }
}
