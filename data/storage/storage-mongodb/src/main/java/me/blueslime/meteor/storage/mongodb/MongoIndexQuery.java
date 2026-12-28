package me.blueslime.meteor.storage.mongodb;

import com.mongodb.client.model.Filters;
import org.bson.BsonRegularExpression;
import org.bson.Document;
import org.bson.conversions.Bson;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.NativeIndex;
import java.util.*;
import java.util.regex.Pattern;
import static com.mongodb.client.model.Filters.*;

/** Exact native query over a scalar projection. User keys/text cannot become Mongo operators. */
final class MongoIndexQuery {
    private MongoIndexQuery() {}

    static String field(String raw) {
        return "q." + NativeIndex.fieldKey(raw);
    }

    static boolean textSupported(StoragePredicate p) {
        return switch (p) {
        case StoragePredicate.Text t -> t.value().indexOf(0) < 0;
        case StoragePredicate.And a ->
            a.terms().stream().allMatch(MongoIndexQuery::textSupported);
        case StoragePredicate.Or o ->
            o.terms().stream().allMatch(MongoIndexQuery::textSupported);
        case StoragePredicate.Not n -> textSupported(n.term());
        case StoragePredicate.Nested n -> textSupported(n.leaf());
        default -> true;
        };
    }

    static Bson where(StoragePredicate predicate) {
        return switch (predicate) {
        case StoragePredicate.All ignored -> new Document();
        case StoragePredicate.Compare(var key, var op, var operand) ->
            compare(key, op, NativeIndex.value(operand));
        case StoragePredicate.Exists(var key, var present) ->
            present ? gt(field(key) + ".r", 0) : eq(field(key) + ".r", 0);
        case StoragePredicate.In(var key, var values) ->
            values.isEmpty()
                ? in("_id", List.of())
                : or(
                    values.stream()
                        .map(
                            v -> compare(
                                key,
                                StoragePredicate.Operator.EQ,
                                NativeIndex.value(v)
                            )
                        )
                        .toList()
                );
        case StoragePredicate.Text t -> text(field(t.key()), t);
        case StoragePredicate.After cursor -> after(cursor.cursor());
        case StoragePredicate.Nested n ->
            nested("q." + NativeIndex.pathKey(n.path()), n.leaf());
        case StoragePredicate.Contains c -> {
            var key = me.blueslime.meteor.storage.runtime.ElementKeys.key(c.key(), c.element());
            yield eq("a", key.fieldHash() + ":" + key.hex());
        }
        case StoragePredicate.And(var terms) ->
            and(terms.stream().map(MongoIndexQuery::where).toList());
        case StoragePredicate.Or(var terms) ->
            or(terms.stream().map(MongoIndexQuery::where).toList());
        case StoragePredicate.Not(var term) -> nor(where(term));
        };
    }

    private static Bson after(StorageCursor cursor) {
        var branches = new ArrayList<Bson>();
        var prefix = new ArrayList<Bson>();
        for (int i = 0; i < cursor.order().size(); i++) {
            var order = cursor.order().get(i);
            var v = NativeIndex.value(cursor.position().get(i).orElse(null));
            String path = field(order.key()), r = path + ".r", k = path + ".k";
            boolean asc = order.direction() == StorageQuery.Direction.ASC;
            var branch = new ArrayList<>(prefix);
            branch.add(
                or(
                    asc ? gt(r, v.rank()) : lt(r, v.rank()),
                    and(eq(r, v.rank()), asc ? gt(k, v.hexKey()) : lt(k, v.hexKey()))
                )
            );
            branches.add(and(branch));
            prefix.add(and(eq(r, v.rank()), eq(k, v.hexKey())));
        }
        return or(branches);
    }

    private static Bson nested(String path, StoragePredicate leaf) {
        return switch (leaf) {
        case StoragePredicate.Compare c ->
            comparePath(path, c.operator(), NativeIndex.value(c.operand()));
        case StoragePredicate.Exists e -> e.present() ? gt(path + ".r", 0) : eq(path + ".r", 0);
        case StoragePredicate.In in ->
            in.values().isEmpty()
                ? in("_id", List.of())
                : or(
                    in.values().stream()
                        .map(
                            v -> comparePath(
                                path,
                                StoragePredicate.Operator.EQ,
                                NativeIndex.value(v)
                            )
                        )
                        .toList()
                );
        case StoragePredicate.Text t -> text(path, t);
        default -> throw new IllegalArgumentException("Unsupported nested scalar predicate");
        };
    }

    private static Bson text(String path, StoragePredicate.Text t) {
        String column = path + (t.mode() == StoragePredicate.Case.SENSITIVE ? ".t" : ".f");
        if (t.match() == StoragePredicate.TextMatch.EQUALS) {
            return and(eq(path + ".r", 4), eq(column, t.normalized()));
        }
        String literal = Pattern.quote(t.normalized()),
            pattern = switch (t.match()) {
            case EQUALS -> throw new AssertionError();
            case CONTAINS -> literal;
            case STARTS_WITH -> "\\A" + literal;
            case ENDS_WITH -> literal + "\\z";
            };
        return and(
            eq(path + ".r", 4),
            new org.bson.BsonDocument(column, new BsonRegularExpression(pattern))
        );
    }

    private static Bson compare(String key, StoragePredicate.Operator op, NativeIndex.Value value) {
        return comparePath(field(key), op, value);
    }

    private static Bson comparePath(
        String path,
        StoragePredicate.Operator op,
        NativeIndex.Value value
    ) {
        String r = path + ".r", k = path + ".k";
        int rank = value.rank();
        String hex = value.hexKey();
        return switch (op) {
        case EQ -> and(eq(r, rank), eq(k, hex));
        case NE -> and(gt(r, 0), nor(and(eq(r, rank), eq(k, hex))));
        case GT -> and(eq(r, rank), gt(k, hex));
        case GTE -> and(eq(r, rank), gte(k, hex));
        case LT -> and(eq(r, rank), lt(k, hex));
        case LTE -> and(eq(r, rank), lte(k, hex));
        };
    }

    static Bson sort(StorageQuery query) {
        var order = new Document();
        for (var item : query.order()) {
            String path = field(item.key());
            int direction = item.direction() == StorageQuery.Direction.ASC ? 1 : -1;
            order.putIfAbsent(path + ".r", direction);
            order.putIfAbsent(path + ".k", direction);
        }
        String id = field("_id");
        order.putIfAbsent(id + ".r", 1);
        order.putIfAbsent(id + ".k", 1);
        return order;
    }
}
