package me.blueslime.meteor.commands.api;

/** Explicit user-facing validation error. Other exceptions are internal command failures. */
public final class ArgumentParseException extends Exception {
    public ArgumentParseException(String message) {
        super(message);
    }
}
