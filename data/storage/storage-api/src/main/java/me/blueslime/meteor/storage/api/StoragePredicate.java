package me.blueslime.meteor.storage.api;

import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;

/** Immutable query syntax. No arbitrary user predicates forwarded to a backend. */
public sealed interface StoragePredicate
    permits StoragePredicate.All,
    StoragePredicate.Compare,
    StoragePredicate.Exists,
    StoragePredicate.In,
    StoragePredicate.Contains,
    StoragePredicate.Text,
    StoragePredicate.Nested,
    StoragePredicate.After,
    StoragePredicate.And,
    StoragePredicate.Or,
    StoragePredicate.Not {
    enum Operator {
        EQ,
        NE,
        GT,
        GTE,
        LT,
        LTE
    }

    enum TextMatch {
        EQUALS,
        CONTAINS,
        STARTS_WITH,
        ENDS_WITH
    }

    enum Case {
        SENSITIVE,
        INSENSITIVE
    }

    /** Literal match, not regex. INSENSITIVE uses Locale.ROOT lowercasing in all engines. */
    record Text(
        String key,
        TextMatch match,
        String value,
        Case mode
    ) implements StoragePredicate {
        public Text {
            Objects.requireNonNull(key);
            Objects.requireNonNull(match);
            Objects.requireNonNull(mode);
            DataValue.string(value);
        }

        public String normalized() {
            return normalize(value, mode);
        }

        public static String normalize(String text, Case mode) {
            return mode == Case.INSENSITIVE ? text.toLowerCase(Locale.ROOT) : text;
        }
    }

    record All() implements StoragePredicate {}

    record Compare(
        String key,
        Operator operator,
        DataValue operand
    ) implements StoragePredicate {
        public Compare {
            Objects.requireNonNull(key);
            Objects.requireNonNull(operator);
            Objects.requireNonNull(operand);
        }
    }

    record Exists(
        String key,
        boolean present
    ) implements StoragePredicate {
        public Exists {
            Objects.requireNonNull(key);
        }
    }

    record In(
        String key,
        List<DataValue> values
    ) implements StoragePredicate {
        public In {
            Objects.requireNonNull(key);
            values = List.copyOf(values);
        }
    }

    record Contains(
        String key,
        DataValue element
    ) implements StoragePredicate {
        public Contains {
            Objects.requireNonNull(key);
            Objects.requireNonNull(element);
        }
    }

    /** A leaf predicate over an explicit object path. No raw BSON/SQL operators. */
    record Nested(
        StoragePath path,
        StoragePredicate leaf
    ) implements StoragePredicate {
        public Nested {
            Objects.requireNonNull(path);
            Objects.requireNonNull(leaf);
            String key = switch (leaf) {
            case Compare c -> c.key();
            case Exists e -> e.key();
            case In i -> i.key();
            case Contains c -> c.key();
            case Text t -> t.key();
            default ->
                throw new IllegalArgumentException(
                    "Nested leaf must be a scalar/array field predicate"
                );
            };
            if (!key.equals(path.leaf())) {
                throw new IllegalArgumentException("Nested leaf key mismatch");
            }
        }
    }

    record After(
        StorageCursor cursor
    ) implements StoragePredicate {
        public After {
            Objects.requireNonNull(cursor);
        }
    }

    record And(
        List<StoragePredicate> terms
    ) implements StoragePredicate {
        public And {
            terms = List.copyOf(terms);
            if (terms.isEmpty()) {
                throw new IllegalArgumentException("Empty AND");
            }
        }
    }

    record Or(
        List<StoragePredicate> terms
    ) implements StoragePredicate {
        public Or {
            terms = List.copyOf(terms);
            if (terms.isEmpty()) {
                throw new IllegalArgumentException("Empty OR");
            }
        }
    }

    record Not(
        StoragePredicate term
    ) implements StoragePredicate {
        public Not {
            Objects.requireNonNull(term);
        }
    }

    static All all() {
        return new All();
    }

    static <T> Compare eq(StorageField<T> field, T value) {
        return compare(field, Operator.EQ, value);
    }

    static <T> Compare compare(StorageField<T> field, Operator op, T value) {
        return new Compare(field.key(), op, field.encode(value));
    }

    static Exists exists(StorageField<?> field, boolean present) {
        return new Exists(field.key(), present);
    }

    static Compare isNull(StorageField<?> field) {
        return new Compare(field.key(), Operator.EQ, DataValue.nil());
    }

    static <T> In in(StorageField<T> field, List<T> values) {
        return new In(field.key(), values.stream().map(field::encode).toList());
    }

    static <T> Contains contains(StorageField<List<T>> field, T element) {
        if (field.encode(List.of(element)) instanceof DataValue.ArrayValue a
            && a.values().size() == 1) {
            return new Contains(field.key(), a.values().getFirst());
        }
        throw new IllegalArgumentException("Not an array codec");
    }

    static Text text(StorageField<?> field, TextMatch match, String value, Case mode) {
        return new Text(field.key(), match, value, mode);
    }

    static And and(StoragePredicate... values) {
        return new And(List.of(values));
    }

    static Or or(StoragePredicate... values) {
        return new Or(List.of(values));
    }

    static Not not(StoragePredicate value) {
        return new Not(value);
    }
}
