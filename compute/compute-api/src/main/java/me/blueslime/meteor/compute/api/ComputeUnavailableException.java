package me.blueslime.meteor.compute.api;

/** Recoverable optional engine failure. Only this failure enables reference-engine retry. */
public final class ComputeUnavailableException extends RuntimeException {
    public ComputeUnavailableException(String message) {
        super(message);
    }

    public ComputeUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
