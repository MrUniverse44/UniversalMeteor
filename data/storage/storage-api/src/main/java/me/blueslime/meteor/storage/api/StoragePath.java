package me.blueslime.meteor.storage.api;

import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;

/**
 * Explicit nested object path. Segments are literal keys, never interpolated as DB syntax. The
 * current portable evaluator traverses objects, not array indexes.
 */
public record StoragePath(
    List<String> segments
) {
    public StoragePath {
        segments = List.copyOf(segments);
        if (segments.size() < 2 || segments.size() > 32) {
            throw new IllegalArgumentException("Nested paths require 2..32 segments");
        }
        for (var segment : segments) {
            if (segment.isBlank() || segment.length() > 256) {
                throw new IllegalArgumentException("Invalid path segment");
            }
            DataValue.string(segment);
        }
    }

    public static StoragePath of(String root, String child, String... rest) {
        var all = new ArrayList<String>();
        all.add(root);
        all.add(child);
        all.addAll(List.of(rest));
        return new StoragePath(all);
    }

    public static StoragePath dotted(String legacy) {
        return new StoragePath(List.of(Objects.requireNonNull(legacy).split("\\.", -1)));
    }

    public String root() {
        return segments.getFirst();
    }

    public String leaf() {
        return segments.getLast();
    }

    public StoragePredicate compare(StoragePredicate.Operator op, DataValue value) {
        return new StoragePredicate.Nested(this, new StoragePredicate.Compare(leaf(), op, value));
    }

    public StoragePredicate eq(DataValue value) {
        return compare(StoragePredicate.Operator.EQ, value);
    }

    public StoragePredicate exists(boolean present) {
        return new StoragePredicate.Nested(this, new StoragePredicate.Exists(leaf(), present));
    }

    public StoragePredicate in(List<DataValue> values) {
        return new StoragePredicate.Nested(this, new StoragePredicate.In(leaf(), values));
    }

    public StoragePredicate contains(DataValue element) {
        return new StoragePredicate.Nested(this, new StoragePredicate.Contains(leaf(), element));
    }

    public StoragePredicate text(
        StoragePredicate.TextMatch match,
        String value,
        StoragePredicate.Case mode
    ) {
        return new StoragePredicate.Nested(
            this,
            new StoragePredicate.Text(leaf(), match, value, mode)
        );
    }
}
