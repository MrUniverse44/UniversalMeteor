package me.blueslime.meteor.configuration.api;

import java.util.*;

/** Object-only path. Use of("a.b") for a literal key, parse("a.b") for two segments. */
public record ConfigPath(
    List<String> segments
) {
    public ConfigPath {
        segments = List.copyOf(segments);
        if (segments.isEmpty()
            || segments.size() > 128
            || segments.stream().anyMatch(String::isEmpty)) {
            throw new IllegalArgumentException(
                "Configuration paths need 1..128 non-empty segments"
            );
        }
    }

    public static ConfigPath of(String... segments) {
        return new ConfigPath(List.of(segments));
    }

    public static ConfigPath parse(String dotted) {
        return new ConfigPath(List.of(Objects.requireNonNull(dotted).split("\\.", -1)));
    }

    public boolean contains(ConfigPath other) {
        return segments.size() <= other.segments.size()
            && other.segments.subList(0, segments.size()).equals(segments);
    }

    /** Escaped segment representation. Diagnostic, not parsed by parse(). */
    @Override
    public String toString() {
        return String.join(
            ".",
            segments.stream().map(s -> s.replace("\\", "\\\\").replace(".", "\\.")).toList()
        );
    }
}
