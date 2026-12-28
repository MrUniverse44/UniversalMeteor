package me.blueslime.meteor.serialization.api;

import java.io.Writer;

/** Bounded output buffer shared by textual format adapters. Intended for one encode operation. */
public final class BoundedTextWriter extends Writer {
    private final int limit;
    private final StringBuilder buffer = new StringBuilder();

    public BoundedTextWriter(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Invalid character limit");
        }
        this.limit = limit;
    }

    @Override
    public void write(char[] chars, int offset, int length) {
        if (length > limit - buffer.length()) {
            throw new SerializationException("Document character limit exceeded");
        }
        buffer.append(chars, offset, length);
    }

    @Override
    public void flush() {}

    @Override
    public void close() {}

    @Override
    public String toString() {
        return buffer.toString();
    }
}
