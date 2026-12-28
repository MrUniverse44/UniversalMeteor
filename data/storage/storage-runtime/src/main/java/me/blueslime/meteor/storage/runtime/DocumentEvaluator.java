package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.serialization.api.*;
import java.util.*;

/** Deterministic reference semantics for future native query compilers. */
final class DocumentEvaluator {
    private DocumentEvaluator() {}

    static void validate(StorageSchema schema, StoragePredicate predicate, StorageLimits limits) {
        int[] nodes = { 0 };
        validate(schema, predicate, limits, 1, nodes);
    }

    private static void validate(
        StorageSchema schema,
        StoragePredicate p,
        StorageLimits l,
        int depth,
        int[] nodes
    ) {
        if (depth > l.maxPredicateDepth() || ++nodes[0] > l.maxPredicateNodes()) {
            throw new StorageException(StorageException.Code.CAPACITY, "Predicate too complex");
        }
        switch (p) {
        case StoragePredicate.All ignored -> {
        }
        case StoragePredicate.Compare(var key, var op, var value) -> {
            var field = schema.field(key);
            l.documentLimits().validate(value);
            if (value != DataValue.nil()) {
                field.decode(value);
            }
            if (op != StoragePredicate.Operator.EQ
                && op != StoragePredicate.Operator.NE
                && !(value instanceof DataValue.NumberValue
                    || value instanceof DataValue.StringValue)) {
                throw new StorageException(
                    StorageException.Code.UNSUPPORTED,
                    "Ordered comparison requires string/number"
                );
            }
        }
        case StoragePredicate.Exists(var key, var present) -> schema.field(key);
        case StoragePredicate.In(var key, var values) -> {
            var field = schema.field(key);
            if (values.size() > l.maxPredicateNodes()) {
                throw new StorageException(StorageException.Code.CAPACITY, "IN limit");
            }
            for (var v : values) {
                l.documentLimits().validate(v);
                if (v != DataValue.nil()) {
                    field.decode(v);
                }
            }
        }
        case StoragePredicate.Contains(var key, var element) -> {
            l.documentLimits().validate(element);
            schema.field(key).decode(DataValue.array(List.of(element)));
        }
        case StoragePredicate.Text(var key, var match, var text, var mode) -> {
            schema.field(key);
            l.documentLimits().validate(DataValue.string(text));
            l.documentLimits().checkScalar(StoragePredicate.Text.normalize(text, mode));
        }
        case StoragePredicate.Nested(var path, var leaf) -> {
            schema.field(path.root());
            if (depth + path.segments().size() > l.maxPredicateDepth()
                || (nodes[0] += path.segments().size()) > l.maxPredicateNodes()) {
                throw new StorageException(
                    StorageException.Code.CAPACITY,
                    "Nested predicate limit"
                );
            }
            switch (leaf) {
            case StoragePredicate.Compare c -> {
                l.documentLimits().validate(c.operand());
                if (c.operator() != StoragePredicate.Operator.EQ
                    && c.operator() != StoragePredicate.Operator.NE
                    && !(c.operand() instanceof DataValue.NumberValue
                        || c.operand() instanceof DataValue.StringValue)) {
                    throw new StorageException(
                        StorageException.Code.UNSUPPORTED,
                        "Ordered comparison requires string/number"
                    );
                }
            }
            case StoragePredicate.Exists ignored -> {
            }
            case StoragePredicate.In i -> {
                if (i.values().size() > l.maxPredicateNodes()) {
                    throw new StorageException(
                        StorageException.Code.CAPACITY,
                        "Nested IN limit"
                    );
                }
                for (var value : i.values()) {
                    l.documentLimits().validate(value);
                }
            }
            case StoragePredicate.Contains c -> l.documentLimits().validate(c.element());
            case StoragePredicate.Text t -> {
                l.documentLimits().validate(DataValue.string(t.value()));
                l.documentLimits().checkScalar(t.normalized());
            }
            default -> throw new IllegalArgumentException("Invalid nested leaf");
            }
        }
        case StoragePredicate.After(var cursor) -> {
            if (!schema.collection().equals(cursor.collection())
                || schema.version() != cursor.schemaVersion()) {
                throw new StorageException(
                    StorageException.Code.VALIDATION,
                    "Cursor schema mismatch"
                );
            }
            for (int i = 0; i < cursor.order().size(); i++) {
                var field = schema.field(cursor.order().get(i).key());
                var value = cursor.position().get(i).orElse(null);
                validateSortValue(value);
                if (value != null) {
                    l.documentLimits().validate(value);
                    field.decode(value);
                }
            }
        }
        case StoragePredicate.And(var terms) -> {
            for (var term : terms) {
                validate(schema, term, l, depth + 1, nodes);
            }
        }
        case StoragePredicate.Or(var terms) -> {
            for (var term : terms) {
                validate(schema, term, l, depth + 1, nodes);
            }
        }
        case StoragePredicate.Not(var term) -> validate(schema, term, l, depth + 1, nodes);
        }
    }

    static boolean matches(DataValue.ObjectValue doc, StoragePredicate p) {
        return switch (p) {
        case StoragePredicate.All ignored -> true;
        case StoragePredicate.Exists(var name, var present) ->
            doc.get(name).isPresent() == present;
        case StoragePredicate.Compare(var name, var op, var operand) ->
            doc.get(name).map(v -> compare(v, operand, op)).orElse(false);
        case StoragePredicate.In(var name, var values) ->
            doc.get(name).map(values::contains).orElse(false);
        case StoragePredicate.Contains(var name, var element) ->
            doc.get(name)
                .filter(DataValue.ArrayValue.class::isInstance)
                .map(DataValue.ArrayValue.class::cast)
                .map(a -> a.values().contains(element))
                .orElse(false);
        case StoragePredicate.Text(var key, var match, var text, var mode) ->
            doc.get(key)
                .filter(DataValue.StringValue.class::isInstance)
                .map(DataValue.StringValue.class::cast)
                .map(
                    v -> {
                        String candidate = StoragePredicate.Text.normalize(
                            v.value(),
                            mode
                        ),
                            needle = StoragePredicate.Text.normalize(text, mode);
                        return switch (match) {
                        case EQUALS -> candidate.equals(needle);
                        case CONTAINS -> candidate.contains(needle);
                        case STARTS_WITH -> candidate.startsWith(needle);
                        case ENDS_WITH -> candidate.endsWith(needle);
                        };
                    }
                )
                .orElse(false);
        case StoragePredicate.Nested(var path, var leaf) -> {
            DataValue value = doc;
            for (var segment : path.segments()) {
                if (!(value instanceof DataValue.ObjectValue object)) {
                    value = null;
                    break;
                }
                value = object.values().get(segment);
                if (value == null) {
                    break;
                }
            }
            yield matches(
                DataValue.object(value == null ? Map.of() : Map.of(path.leaf(), value)),
                leaf
            );
        }
        case StoragePredicate.After(var cursor) -> {
            int compared = 0;
            for (int i = 0; i < cursor.order().size(); i++) {
                var item = cursor.order().get(i);
                int c = sort(
                    doc.values().get(item.key()),
                    cursor.position().get(i).orElse(null)
                );
                if (c != 0) {
                    compared = item.direction() == StorageQuery.Direction.ASC ? c : -c;
                    break;
                }
            }
            yield compared > 0;
        }
        case StoragePredicate.And(var terms) -> terms.stream().allMatch(t -> matches(doc, t));
        case StoragePredicate.Or(var terms) -> terms.stream().anyMatch(t -> matches(doc, t));
        case StoragePredicate.Not(var term) -> !matches(doc, term);
        };
    }

    private static boolean compare(DataValue left, DataValue right, StoragePredicate.Operator op) {
        if (op == StoragePredicate.Operator.EQ) {
            return left.equals(right);
        }
        if (op == StoragePredicate.Operator.NE) {
            return !left.equals(right);
        }
        int result;
        if (left instanceof DataValue.NumberValue n && right instanceof DataValue.NumberValue m) {
            result = n.value().compareTo(m.value());
        } else if (left instanceof DataValue.StringValue s
            && right instanceof DataValue.StringValue t) {
            result = s.value().compareTo(t.value());
        } else {
            return false;
        }
        return switch (op) {
        case GT -> result > 0;
        case GTE -> result >= 0;
        case LT -> result < 0;
        case LTE -> result <= 0;
        default -> throw new AssertionError();
        };
    }

    static Comparator<StorageDocument> comparator(
        StorageSchema schema,
        List<StorageQuery.Order> order
    ) {
        Comparator<StorageDocument> result = (a, b) -> 0;
        for (var item : order) {
            schema.field(item.key());
            Comparator<StorageDocument> cmp = (a, b) -> sort(
                a.data().values().get(item.key()),
                b.data().values().get(item.key())
            );
            if (item.direction() == StorageQuery.Direction.DESC) {
                cmp = cmp.reversed();
            }
            result = result.thenComparing(cmp);
        }
        return result.thenComparing(StorageDocument::id);
    }

    static StoragePage<StorageDocument> page(
        StorageSchema schema,
        StorageQuery q,
        List<StorageDocument> items,
        OptionalInt next
    ) {
        return new StoragePage<>(
            items,
            next,
            next.isPresent()
                && !items.isEmpty()
                && StorageCursor.effectiveOrder(q.order()).size() <= 9
                    ? Optional.of(StorageCursor.from(schema, q.order(), items.getLast()))
                    : Optional.empty()
        );
    }

    static void validateSortValue(DataValue v) {
        rank(v);
    }

    private static int rank(DataValue v) {
        if (v == null) {
            return 0;
        }
        if (v == DataValue.nil()) {
            return 1;
        }
        if (v instanceof DataValue.BooleanValue) {
            return 2;
        }
        if (v instanceof DataValue.NumberValue) {
            return 3;
        }
        if (v instanceof DataValue.StringValue) {
            return 4;
        }
        throw new StorageException(
            StorageException.Code.UNSUPPORTED,
            "Cannot order object/array fields"
        );
    }

    private static int sort(DataValue a, DataValue b) {
        int ra = rank(a), rb = rank(b);
        if (ra != rb) {
            return Integer.compare(ra, rb);
        }
        return switch (ra) {
        case 0, 1 -> 0;
        case 2 ->
            Boolean.compare(
                ((DataValue.BooleanValue) a).value(),
                ((DataValue.BooleanValue) b).value()
            );
        case 3 ->
            ((DataValue.NumberValue) a)
                .value()
                .compareTo(((DataValue.NumberValue) b).value());
        case 4 ->
            ((DataValue.StringValue) a)
                .value()
                .compareTo(((DataValue.StringValue) b).value());
        default -> throw new AssertionError();
        };
    }

    static DataValue.ObjectValue mutate(
        StorageSchema schema,
        DataValue.ObjectValue doc,
        StorageMutation mutation,
        StorageLimits limits
    ) {
        if (mutation.operations().size() > limits.maxMutationOperations()) {
            throw new StorageException(StorageException.Code.CAPACITY, "Mutation operation limit");
        }
        var copy = new LinkedHashMap<>(doc.values());
        for (var op : mutation.operations()) {
            schema.field(op.key());
            switch (op) {
            case StorageMutation.SetValue(var key, var value) -> copy.put(key, value);
            case StorageMutation.Unset(var key) -> copy.remove(key);
            case StorageMutation.Increment(var key, var amount) -> {
                copy.put(key, increment(copy.get(key), amount, key, limits));
            }
            case StorageMutation.AddUnique(var key, var value) -> {
                var values = array(copy.get(key), key);
                if (!values.contains(value)) {
                    values.add(value);
                }
                copy.put(key, DataValue.array(values));
            }
            case StorageMutation.SetPath(var path, var value) -> {
                limits.documentLimits().validate(value);
                changeNested(copy, path, 0, old -> value, true, limits);
            }
            case StorageMutation.UnsetPath(var path) ->
                changeNested(copy, path, 0, old -> null, false, limits);
            case StorageMutation.IncrementPath(var path, var amount) ->
                changeNested(
                    copy,
                    path,
                    0,
                    old -> increment(old, amount, path.toString(), limits),
                    true,
                    limits
                );
            case StorageMutation.RemoveValue(var key, var value) -> {
                if (copy.containsKey(key)) {
                    var values = array(copy.get(key), key);
                    values.removeIf(value::equals);
                    copy.put(key, DataValue.array(values));
                }
            }
            }
        }
        var result = DataValue.object(copy);
        limits.documentLimits().validate(result);
        schema.validate(result);
        return result;
    }

    private static DataValue increment(
        DataValue old,
        java.math.BigDecimal amount,
        String key,
        StorageLimits limits
    ) {
        if (!(old instanceof DataValue.NumberValue n)) {
            throw new StorageException(
                StorageException.Code.VALIDATION,
                "Increment requires existing numeric field: " + key
            );
        }
        limits.documentLimits().checkNumber(amount.toString());
        if (Math.abs((long) n.value().scale() - amount.scale()) > 4096L) {
            throw new StorageException(
                StorageException.Code.CAPACITY,
                "Increment scale gap exceeds limit"
            );
        }
        return DataValue.number(n.value().add(amount));
    }

    private static void changeNested(
        Map<String, DataValue> doc,
        StoragePath path,
        int at,
        java.util.function.UnaryOperator<DataValue> update,
        boolean create,
        StorageLimits limits
    ) {
        if (path.segments().size() > limits.documentLimits().maxDepth()) {
            throw new StorageException(StorageException.Code.CAPACITY, "Mutation path depth");
        }
        String key = path.segments().get(at);
        DataValue old = doc.get(key);
        if (at + 1 == path.segments().size()) {
            DataValue value = update.apply(old);
            if (value == null) {
                doc.remove(key);
            } else {
                doc.put(key, value);
            }
            return;
        }
        if (old == null && !create) {
            return;
        }
        if (old != null && !(old instanceof DataValue.ObjectValue)) {
            throw new StorageException(
                StorageException.Code.VALIDATION,
                "Path crosses non-object field: " + key
            );
        }
        var child = old == null
            ? new LinkedHashMap<String, DataValue>()
            : new LinkedHashMap<>(((DataValue.ObjectValue) old).values());
        changeNested(child, path, at + 1, update, create, limits);
        doc.put(key, DataValue.object(child));
    }

    private static ArrayList<DataValue> array(DataValue v, String key) {
        if (v == null) {
            return new ArrayList<>();
        }
        if (v instanceof DataValue.ArrayValue a) {
            return new ArrayList<>(a.values());
        }
        throw new StorageException(
            StorageException.Code.VALIDATION,
            "Collection mutation requires an array: " + key
        );
    }
}
