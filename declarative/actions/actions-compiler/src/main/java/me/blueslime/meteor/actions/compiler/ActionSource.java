package me.blueslime.meteor.actions.compiler;

import java.util.Objects;

/** Diagnostic origin for a compiled source line, including expansion context. */
public record ActionSource(
    String origin,
    int line,
    String text
) {
    public ActionSource {
        Objects.requireNonNull(origin);
        Objects.requireNonNull(text);
        if (line < 1 || origin.length() > 4096) {
            throw new IllegalArgumentException("Action source");
        }
    }

    public String location() {
        return origin + ":" + line;
    }

    public ActionSource withText(String value) {
        return new ActionSource(origin, line, value);
    }
}
