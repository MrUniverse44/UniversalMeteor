package me.blueslime.meteor.actions.compiler;

/** Compiler error associated with a source location (memory/file and 1-based line). */
public final class ActionCompileException extends IllegalArgumentException {
    private final ActionSource source;

    public ActionCompileException(ActionSource source, String message, Throwable cause) {
        super(source.location() + ": " + message, cause);
        this.source = source;
    }

    public ActionCompileException(ActionSource source, String message) {
        this(source, message, null);
    }

    public ActionSource source() {
        return source;
    }
}
