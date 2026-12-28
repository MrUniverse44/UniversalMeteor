package me.blueslime.meteor.platforms.scheduler;

/** Accepted work has not physically exited. Shutdown can be retried. */
public final class SchedulerShutdownException extends IllegalStateException {
    public SchedulerShutdownException(String message) {
        super(message);
    }

    public SchedulerShutdownException(String message, Throwable cause) {
        super(message, cause);
    }
}
