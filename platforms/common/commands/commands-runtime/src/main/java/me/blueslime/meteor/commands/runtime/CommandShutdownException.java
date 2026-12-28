package me.blueslime.meteor.commands.runtime;

/**
 * The runtime has sealed admissions but cannot prove all accepted callbacks have retired. Retry
 * close later.
 */
public final class CommandShutdownException extends IllegalStateException {
    public CommandShutdownException(String message) {
        super(message);
    }

    public CommandShutdownException(String message, Throwable cause) {
        super(message, cause);
    }
}
