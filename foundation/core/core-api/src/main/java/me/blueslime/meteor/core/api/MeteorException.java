package me.blueslime.meteor.core.api;

import java.util.Objects;

/** Base for machine-identifiable Meteor failures without imposing a logging backend. */
public class MeteorException extends RuntimeException {
    private final NamespacedKey code;

    public MeteorException(NamespacedKey code, String message) {
        this(code, message, null);
    }

    public MeteorException(NamespacedKey code, String message, Throwable cause) {
        super(Objects.requireNonNull(message, "message"), cause);
        this.code = Objects.requireNonNull(code, "code");
    }

    public NamespacedKey code() {
        return code;
    }
}
