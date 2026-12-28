package me.blueslime.meteor.storage.api;

/** Operational failure, never represented as an empty query or a successful write. */
public final class StorageException extends RuntimeException {
    public enum Code {
        VALIDATION,
        CODEC,
        CONSTRAINT,
        CAPACITY,
        IO,
        COMMIT_UNKNOWN,
        CORRUPT_DATA,
        CLOSED,
        OWNERSHIP,
        UNSUPPORTED
    }

    private final Code code;

    public StorageException(Code code, String message) {
        super(message);
        this.code = java.util.Objects.requireNonNull(code);
    }

    public StorageException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = java.util.Objects.requireNonNull(code);
    }

    public Code code() {
        return code;
    }
}
