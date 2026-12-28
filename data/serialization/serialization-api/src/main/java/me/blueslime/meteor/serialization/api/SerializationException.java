package me.blueslime.meteor.serialization.api;

/** Invalid data or a failed codec/format conversion. */
public final class SerializationException extends RuntimeException {
    public SerializationException(String message) {
        super(message);
    }

    public SerializationException(String message, Throwable cause) {
        super(message, cause);
    }
}
