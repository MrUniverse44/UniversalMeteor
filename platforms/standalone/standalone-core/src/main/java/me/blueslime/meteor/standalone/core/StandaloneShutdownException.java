package me.blueslime.meteor.standalone.core;

/** Retry from the host control caller after the reported work has retired. */
public final class StandaloneShutdownException extends IllegalStateException {
    public StandaloneShutdownException(String message) {
        super(message);
    }

    public StandaloneShutdownException(String message, Throwable cause) {
        super(message, cause);
    }
}
