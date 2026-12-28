package me.blueslime.meteor.expressions.api;

public final class ExpressionException extends IllegalArgumentException {
    private final int offset;

    public ExpressionException(String message, int offset) {
        super(message + " at " + offset);
        this.offset = offset;
    }

    public int offset() {
        return offset;
    }
}
