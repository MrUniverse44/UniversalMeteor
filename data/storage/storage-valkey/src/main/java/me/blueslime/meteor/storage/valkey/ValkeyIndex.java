package me.blueslime.meteor.storage.valkey;

import me.blueslime.meteor.serialization.api.DataValue;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * All scores are zero. Member order is ASCII rank + exact canonical binary key as hex + delimiter
 * below all hex digits + fixed-length identity hash. No IEEE score precision loss.
 */
final class ValkeyIndex {
    private static final HexFormat HEX = HexFormat.of();

    record Range(
        String min,
        String max
    ) {}

    record Projection(
        List<String> members,
        List<String> unique
    ) {
        Projection {
            members = List.copyOf(members);
            unique = List.copyOf(unique);
        }

        String json() {
            return new me.blueslime.meteor.serialization.json.JsonFormat()
                .encode(
                    DataValue.object(
                        Map.of(
                            "m",
                            DataValue.array(
                                members.stream()
                                    .map(
                                        v -> (DataValue) DataValue
                                            .string(
                                                v
                                            )
                                    )
                                    .toList()
                            ),
                            "u",
                            DataValue.array(
                                unique.stream()
                                    .map(
                                        v -> (DataValue) DataValue
                                            .string(
                                                v
                                            )
                                    )
                                    .toList()
                            )
                        )
                    )
                );
        }
    }

    static String key(UniqueKeys.Key key) {
        return key.fieldHash() + ":" + key.hex();
    }

    static Projection project(
        StorageSchema schema,
        NativeIndex.Layout layout,
        DataValue.ObjectValue row,
        String idHash
    ) {
        var members = new ArrayList<String>();
        layout.project(row)
            .forEach(
                (field, value) -> {
                    members.add(
                        field
                            + ":"
                            + value.rank()
                            + ":"
                            + value.hexKey()
                            + "!"
                            + idHash
                    );
                    if (value.rank() == 4) {
                        members.add(
                            field
                                + ":T:"
                                + HEX.formatHex(value.original())
                                + "!"
                                + idHash
                        );
                        members.add(
                            field
                                + ":F:"
                                + HEX.formatHex(value.folded())
                                + "!"
                                + idHash
                        );
                    }
                }
            );
        for (var key : ElementKeys.project(schema, row)) {
            members.add(key.fieldHash() + ":A:" + key.hex() + "!" + idHash);
        }
        return new Projection(
            members,
            UniqueKeys.project(schema, row).stream().map(ValkeyIndex::key).toList()
        );
    }

    static Optional<List<Range>> ranges(StorageSchema schema, StoragePredicate predicate) {
        try {
            return switch (predicate) {
            case StoragePredicate.Compare c ->
                indexed(schema, c.key())
                    ? compare(c.key(), c.operator(), NativeIndex.value(c.operand()))
                    : Optional.empty();
            case StoragePredicate.Exists e ->
                indexed(schema, e.key())
                    ? Optional.of(
                        List.of(
                            new Range(
                                "["
                                    + field(e.key())
                                    + (e.present() ? "1:" : "0:"),
                                "["
                                    + field(e.key())
                                    + (e.present() ? "4:~" : "0:~")
                            )
                        )
                    )
                    : Optional.empty();
            case StoragePredicate.In in -> {
                if (!indexed(schema, in.key())) {
                    yield Optional.empty();
                }
                var ranges = new LinkedHashSet<Range>();
                for (var value : in.values()) {
                    ranges.addAll(
                        compare(
                            in.key(),
                            StoragePredicate.Operator.EQ,
                            NativeIndex.value(value)
                        )
                            .orElseThrow()
                    );
                }
                yield Optional.of(List.copyOf(ranges));
            }
            case StoragePredicate.Text t ->
                indexed(schema, t.key()) ? text(field(t.key()), t) : Optional.empty();
            case StoragePredicate.Nested n ->
                schema.field(n.path().root()).pathIndexes().contains(n.path())
                    ? nested(NativeIndex.pathKey(n.path()) + ":", n.leaf())
                    : Optional.empty();
            case StoragePredicate.Contains c -> {
                if (!schema.field(c.key()).arrayIndexed()) {
                    yield Optional.empty();
                }
                var key = ElementKeys.key(c.key(), c.element());
                String prefix = key.fieldHash() + ":A:" + key.hex() + "!";
                yield Optional.of(List.of(new Range("[" + prefix, "[" + prefix + "~")));
            }
            default -> Optional.empty();
            };
        } catch (StorageException unsupported) {
            return Optional.empty();
        }
    }

    private static Optional<List<Range>> text(String field, StoragePredicate.Text t) {
        if (t.match() != StoragePredicate.TextMatch.EQUALS
            && t.match() != StoragePredicate.TextMatch.STARTS_WITH) {
            return Optional.empty();
        }
        byte[] bytes = t.normalized().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > NativeIndex.MAX_KEY_BYTES) {
            return Optional.empty();
        }
        String prefix = field
            + (t.mode() == StoragePredicate.Case.SENSITIVE ? "T:" : "F:")
            + HEX.formatHex(bytes)
            + (t.match() == StoragePredicate.TextMatch.EQUALS ? "!" : "");
        return Optional.of(List.of(new Range("[" + prefix, "[" + prefix + "~")));
    }

    private static Optional<List<Range>> nested(String field, StoragePredicate p) {
        return switch (p) {
        case StoragePredicate.Compare c ->
            compareField(field, c.operator(), NativeIndex.value(c.operand()));
        case StoragePredicate.Exists e ->
            Optional.of(
                List.of(
                    new Range(
                        "[" + field + (e.present() ? "1:" : "0:"),
                        "[" + field + (e.present() ? "4:~" : "0:~")
                    )
                )
            );
        case StoragePredicate.In in -> {
            var ranges = new LinkedHashSet<Range>();
            for (var value : in.values()) {
                ranges.addAll(
                    compareField(
                        field,
                        StoragePredicate.Operator.EQ,
                        NativeIndex.value(value)
                    )
                        .orElseThrow()
                );
            }
            yield Optional.of(List.copyOf(ranges));
        }
        case StoragePredicate.Text t -> text(field, t);
        default -> Optional.empty();
        };
    }

    private static boolean indexed(StorageSchema schema, String key) {
        return schema.field(key).queryIndexed();
    }

    private static String field(String key) {
        return NativeIndex.fieldKey(key) + ":";
    }

    private static Optional<List<Range>> compare(
        String key,
        StoragePredicate.Operator op,
        NativeIndex.Value v
    ) {
        return compareField(field(key), op, v);
    }

    private static Optional<List<Range>> compareField(
        String field,
        StoragePredicate.Operator op,
        NativeIndex.Value v
    ) {
        String rank = field + v.rank() + ":", exact = rank + v.hexKey() + "!";
        return Optional.of(
            switch (op) {
            case EQ -> List.of(new Range("[" + exact, "[" + exact + "~"));
            case NE ->
                List.of(
                    new Range("[" + field + "1:", "(" + exact),
                    new Range("(" + exact + "~", "[" + field + "4:~")
                );
            case GT -> List.of(new Range("(" + exact + "~", "[" + rank + "~"));
            case GTE -> List.of(new Range("[" + exact, "[" + rank + "~"));
            case LT -> List.of(new Range("[" + rank, "(" + exact));
            case LTE -> List.of(new Range("[" + rank, "[" + exact + "~"));
            }
        );
    }
}
