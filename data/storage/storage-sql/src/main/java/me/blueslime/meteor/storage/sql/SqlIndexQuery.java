package me.blueslime.meteor.storage.sql;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.NativeIndex;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;

/** Parameterized SQL over portable scalar projection rows. All identifiers are driver-derived. */
final class SqlIndexQuery {
    record Fragment(
        String sql,
        List<Object> params
    ) {
        Fragment {
            params = List.copyOf(params);
        }
    }

    private final String fields, elements;
    private final SqlDialect dialect;

    SqlIndexQuery(String fields, String elements, SqlDialect dialect) {
        this.fields = fields;
        this.elements = elements;
        this.dialect = dialect;
    }

    Fragment where(StoragePredicate predicate) {
        return switch (predicate) {
        case StoragePredicate.All ignored -> new Fragment("1=1", List.of());
        case StoragePredicate.Compare(var key, var op, var operand) ->
            compare(key, op, NativeIndex.value(operand));
        case StoragePredicate.Exists(var key, var present) ->
            match(key, present ? "value_rank>0" : "value_rank=0");
        case StoragePredicate.In(var key, var values) ->
            values.isEmpty()
                ? new Fragment("1=0", List.of())
                : join(
                    " OR ",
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
        case StoragePredicate.Text(var key, var mode, var value, var casing) ->
            text(key, mode, StoragePredicate.Text.normalize(value, casing), casing);
        case StoragePredicate.After cursor -> after(cursor.cursor());
        case StoragePredicate.Nested n -> nested(NativeIndex.pathKey(n.path()), n.leaf());
        case StoragePredicate.Contains c -> {
            var key = me.blueslime.meteor.storage.runtime.ElementKeys.key(c.key(), c.element());
            yield new Fragment(
                "d.id_hash IN (SELECT id_hash FROM "
                    + elements
                    + " WHERE field_hash=? AND key_bytes=?)",
                List.of(key.fieldHash(), key.bytes())
            );
        }
        case StoragePredicate.And(var terms) ->
            join(" AND ", terms.stream().map(this::where).toList());
        case StoragePredicate.Or(var terms) ->
            join(" OR ", terms.stream().map(this::where).toList());
        case StoragePredicate.Not(var term) -> {
            var f = where(term);
            yield new Fragment("NOT (" + f.sql() + ")", f.params());
        }
        };
    }

    /**
     * Positive scalar equality identifies each document at most once via (id_hash,field_hash). A
     * selective SQLite query can start from this indexed relation rather than walk the order-field
     * index. Residual predicates retain the original semantics.
     */
    record Anchor(
        Fragment condition,
        StoragePredicate residual
    ) {}

    Optional<Anchor> equalityAnchor(StoragePredicate predicate) {
        if (predicate instanceof StoragePredicate.Compare compare
            && compare.operator() == StoragePredicate.Operator.EQ) {
            var value = NativeIndex.value(compare.operand());
            return Optional.of(
                new Anchor(
                    new Fragment(
                        "f.field_hash=? AND f.value_rank=? AND f.sort_key=?",
                        List.of(
                            NativeIndex.fieldKey(compare.key()),
                            value.rank(),
                            value.key()
                        )
                    ),
                    StoragePredicate.all()
                )
            );
        }
        if (predicate instanceof StoragePredicate.Text text
            && text.match() == StoragePredicate.TextMatch.EQUALS
            && text.mode() == StoragePredicate.Case.INSENSITIVE) {
            return Optional.of(
                new Anchor(
                    new Fragment(
                        "f.field_hash=? AND f.value_rank=4 AND f.text_fold=?",
                        List.of(
                            NativeIndex.fieldKey(text.key()),
                            text.normalized().getBytes(StandardCharsets.UTF_8)
                        )
                    ),
                    StoragePredicate.all()
                )
            );
        }
        if (predicate instanceof StoragePredicate.And and) {
            for (int i = 0; i < and.terms().size(); i++) {
                var term = and.terms().get(i);
                // Direct leaf only. An arbitrary nested AND/OR must remain a residual filter.
                if (!(term instanceof StoragePredicate.Compare
                    || term instanceof StoragePredicate.Text)) {
                    continue;
                }
                var anchor = equalityAnchor(term);
                if (anchor.isPresent()) {
                    var remainder = new ArrayList<>(and.terms());
                    remainder.remove(i);
                    var residual = remainder.isEmpty()
                        ? StoragePredicate.all()
                        : remainder.size() == 1
                            ? remainder.getFirst()
                            : new StoragePredicate.And(remainder);
                    return Optional.of(new Anchor(anchor.get().condition(), residual));
                }
            }
        }
        return Optional.empty();
    }

    private Fragment after(StorageCursor cursor) {
        var branches = new ArrayList<Fragment>();
        var prefix = new ArrayList<Fragment>();
        for (int i = 0; i < cursor.order().size(); i++) {
            var order = cursor.order().get(i);
            var v = NativeIndex.value(cursor.position().get(i).orElse(null));
            String op = order.direction() == StorageQuery.Direction.ASC ? ">" : "<";
            var branch = new ArrayList<>(prefix);
            branch.add(
                match(
                    order.key(),
                    "(value_rank" + op + "? OR (value_rank=? AND sort_key" + op + "?))",
                    v.rank(),
                    v.rank(),
                    v.key()
                )
            );
            branches.add(join(" AND ", branch));
            prefix.add(match(order.key(), "value_rank=? AND sort_key=?", v.rank(), v.key()));
        }
        return join(" OR ", branches);
    }

    private Fragment nested(String hash, StoragePredicate leaf) {
        return switch (leaf) {
        case StoragePredicate.Compare c ->
            compareHash(hash, c.operator(), NativeIndex.value(c.operand()));
        case StoragePredicate.Exists e ->
            matchHash(hash, e.present() ? "value_rank>0" : "value_rank=0");
        case StoragePredicate.In in ->
            in.values().isEmpty()
                ? new Fragment("1=0", List.of())
                : join(
                    " OR ",
                    in.values().stream()
                        .map(
                            v -> compareHash(
                                hash,
                                StoragePredicate.Operator.EQ,
                                NativeIndex.value(v)
                            )
                        )
                        .toList()
                );
        case StoragePredicate.Text t -> textHash(hash, t.match(), t.normalized(), t.mode());
        default -> throw new IllegalArgumentException("Unsupported nested scalar predicate");
        };
    }

    private Fragment compare(String key, StoragePredicate.Operator op, NativeIndex.Value value) {
        return compareHash(NativeIndex.fieldKey(key), op, value);
    }

    private Fragment compareHash(
        String hash,
        StoragePredicate.Operator op,
        NativeIndex.Value value
    ) {
        int value_rank = value.rank();
        byte[] bytes = value.key();
        return switch (op) {
        case EQ -> matchHash(hash, "value_rank=? AND sort_key=?", value_rank, bytes);
        case NE ->
            matchHash(
                hash,
                "value_rank>0 AND NOT (value_rank=? AND sort_key=?)",
                value_rank,
                bytes
            );
        case GT -> matchHash(hash, "value_rank=? AND sort_key>?", value_rank, bytes);
        case GTE -> matchHash(hash, "value_rank=? AND sort_key>=?", value_rank, bytes);
        case LT -> matchHash(hash, "value_rank=? AND sort_key<?", value_rank, bytes);
        case LTE -> matchHash(hash, "value_rank=? AND sort_key<=?", value_rank, bytes);
        };
    }

    private Fragment text(
        String key,
        StoragePredicate.TextMatch match,
        String value,
        StoragePredicate.Case casing
    ) {
        return textHash(NativeIndex.fieldKey(key), match, value, casing);
    }

    private Fragment textHash(
        String hash,
        StoragePredicate.TextMatch match,
        String value,
        StoragePredicate.Case casing
    ) {
        byte[] needle = value.getBytes(StandardCharsets.UTF_8);
        String column = casing == StoragePredicate.Case.SENSITIVE ? "text_raw" : "text_fold";
        if (match == StoragePredicate.TextMatch.EQUALS) {
            return matchHash(hash, "value_rank=4 AND " + column + "=?", needle);
        }
        if (needle.length == 0) {
            return matchHash(hash, "value_rank=4");
        }
        String locate = switch (dialect) {
        case SQLITE -> "instr(" + column + ",?)";
        case POSTGRESQL -> "position(? in " + column + ")";
        case MYSQL, MARIADB -> "locate(?," + column + ")";
        };
        var length = dialect == SqlDialect.SQLITE
            ? "length(" + column + ")"
            : "octet_length(" + column + ")";
        String suffix = dialect == SqlDialect.POSTGRESQL
            ? "substring(" + column + " from " + length + "-?+1)"
            : "substr(" + column + "," + length + "-?+1)";
        return switch (match) {
        case EQUALS -> throw new AssertionError("Handled literal equality");
        case CONTAINS -> matchHash(hash, "value_rank=4 AND " + locate + ">0", needle);
        case STARTS_WITH -> matchHash(hash, "value_rank=4 AND " + locate + "=1", needle);
        case ENDS_WITH ->
            matchHash(
                hash,
                "value_rank=4 AND " + length + ">=? AND " + suffix + "=?",
                needle.length,
                needle.length,
                needle
            );
        };
    }

    private Fragment match(String key, String expr, Object... args) {
        return matchHash(NativeIndex.fieldKey(key), expr, args);
    }

    private Fragment matchHash(String hash, String expr, Object... args) {
        var params = new ArrayList<Object>();
        params.add(hash);
        params.addAll(List.of(args));
        return new Fragment(
            "d.id_hash IN (SELECT id_hash FROM "
                + fields
                + " WHERE field_hash=? AND "
                + expr
                + ")",
            params
        );
    }

    private static Fragment join(String delimiter, List<Fragment> parts) {
        var params = new ArrayList<Object>();
        parts.forEach(f -> params.addAll(f.params()));
        return new Fragment(
            "(" + String.join(delimiter, parts.stream().map(Fragment::sql).toList()) + ")",
            params
        );
    }

    static void bind(PreparedStatement p, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            Object v = params.get(i);
            int k = i + 1;
            if (v instanceof byte[] b) {
                p.setBytes(k, b);
            } else if (v instanceof Integer n) {
                p.setInt(k, n);
            } else if (v instanceof Long n) {
                p.setLong(k, n);
            } else {
                p.setString(k, (String) v);
            }
        }
    }
}
