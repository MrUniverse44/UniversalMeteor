package me.blueslime.meteor.storage.sqlite;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.sql.DriverManager;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeIndexQueryTest {
    @TempDir
    Path dir;
    private static final StorageField<String> ID = StorageField.id(Codecs.STRING);
    private static final StorageField<BigDecimal> N = StorageField.required("amount", Codecs.DECIMAL).indexed();
    private static final StorageField<String> TEXT = StorageField.nullable("display.name", Codecs.STRING).secondary();
    private static final StorageField<String> BODY = StorageField.required("body", Codecs.STRING).unindexed();
    private final StorageSchema schema = new StorageSchema(
        NamespacedKey.parse("test:query"),
        1,
        ID,
        List.of(N, TEXT, BODY)
    );

    private String url() {
        return "jdbc:sqlite:" + dir.resolve("native.db");
    }

    private DocumentStore open() {
        return SqliteStorage.connect(
            url(),
            null,
            null,
            schema,
            StorageLimits.defaults(),
            3,
            Duration.ofSeconds(5)
        );
    }

    private static DataValue.ObjectValue row(
        String id,
        String number,
        String text,
        boolean present
    ) {
        var data = new LinkedHashMap<String, DataValue>();
        data.put(ID.key(), DataValue.string(id));
        data.put(N.key(), DataValue.number(new BigDecimal(number)));
        data.put(BODY.key(), DataValue.string("not indexed"));
        if (present) {
            data.put(TEXT.key(), text == null ? DataValue.nil() : DataValue.string(text));
        }
        return DataValue.object(data);
    }

    private static List<StorageId> ids(StoragePage<StorageDocument> page) {
        return page.items().stream().map(StorageDocument::id).toList();
    }

    @Test
    void nativeQueriesAgreeWithReferenceAcrossTypesAndLiteralUnicode() {
        try (var nativeStore = open();
            var reference = new MemoryDocumentStore(schema, StorageLimits.defaults())) {
            var data = List.of(
                row("a", "-100", "Ñandú %_ x", true),
                row("b", "-1.01", "ñANDÚ", true),
                row("c", "0", "", true),
                row("d", "1.001", "İstanbul", true),
                row("e", "1.01", "foo\\bar", true),
                row("f", "1e100", null, true),
                row("g", "-1e-100", null, false),
                row("h", "1.001", "z😀", true),
                row("i", "1.001", "z\uE000", true)
            );
            for (var r : data) {
                assertTrue(nativeStore.insert(r).applied());
                assertTrue(reference.insert(r).applied());
            }
            var predicates = List.of(
                StoragePredicate.all(),
                N.gt(new BigDecimal("-1.01")),
                N.lt(new BigDecimal("0")),
                N.eq(new BigDecimal("1.0010")),
                N.ne(new BigDecimal("1.001")),
                N.in(List.of(new BigDecimal("0"), new BigDecimal("1.01"))),
                TEXT.exists(),
                TEXT.missing(),
                TEXT.isNull(),
                TEXT.textContains("%_", StoragePredicate.Case.INSENSITIVE),
                TEXT.startsWith("ÑA", StoragePredicate.Case.INSENSITIVE),
                TEXT.endsWith("dÚ", StoragePredicate.Case.INSENSITIVE),
                TEXT.textEquals("ñandú", StoragePredicate.Case.INSENSITIVE),
                TEXT.startsWith("istanbul", StoragePredicate.Case.INSENSITIVE),
                TEXT.endsWith("\\bar", StoragePredicate.Case.SENSITIVE),
                StoragePredicate.not(TEXT.isNull()),
                StoragePredicate.and(N.gte(BigDecimal.ZERO), TEXT.exists()),
                StoragePredicate.or(TEXT.missing(), N.gt(new BigDecimal("1000")))
            );
            for (var p : predicates) {
                assertEquals(QueryPlan.NATIVE, nativeStore.countPlan(p), p.toString());
                assertEquals(
                    reference.count(p),
                    nativeStore.count(p, QueryMode.REQUIRE_NATIVE),
                    p.toString()
                );
                for (var dir : StorageQuery.Direction.values()) {
                    var q = StorageQuery.where(p).orderBy(N, dir).orderBy(TEXT, dir).page(2, 0);
                    for (int off = 0; off < 12; off += 2) {
                        var page = q.page(2, off);
                        assertEquals(QueryPlan.NATIVE, nativeStore.queryPlan(page));
                        var n = nativeStore.query(page.nativeOnly());
                        var r = reference.query(page);
                        assertEquals(ids(r), ids(n), page.toString());
                        assertEquals(r.nextOffset(), n.nextOffset());
                    }
                }
            }
            var idAnd = StoragePredicate.and(ID.eq("a"), BODY.eq("not indexed"));
            assertEquals(QueryPlan.DIRECT_IDENTITIES, nativeStore.countPlan(idAnd));
            assertEquals(1, nativeStore.count(idAnd, QueryMode.REQUIRE_NATIVE));
            assertEquals(
                QueryPlan.DIRECT_IDENTITIES,
                nativeStore.queryPlan(StorageQuery.where(ID.in(List.of("a", "z", "b"))))
            );
            assertEquals(
                2,
                nativeStore.count(ID.in(List.of("a", "z", "b")), QueryMode.REQUIRE_NATIVE)
            );
            assertEquals(
                QueryPlan.BOUNDED_SCAN,
                nativeStore.queryPlan(StorageQuery.where(BODY.eq("not indexed")))
            );
            var residual = StorageQuery.where(
                StoragePredicate.and(
                    N.gt(new BigDecimal("0")),
                    BODY.eq("not indexed")
                )
            );
            assertEquals(QueryPlan.NATIVE_CANDIDATES, nativeStore.queryPlan(residual));
            assertEquals(ids(reference.query(residual)), ids(nativeStore.query(residual)));
            assertThrows(StorageException.class, () -> nativeStore.query(residual.nativeOnly()));
            assertEquals(
                List.of(StorageId.of("b"), StorageId.of("c")),
                ids(
                    nativeStore.query(
                        StorageQuery.all().page(2, 0).afterId(ID, "a").nativeOnly()
                    )
                )
            );
            assertEquals(
                StorageException.Code.UNSUPPORTED,
                assertThrows(
                    StorageException.class,
                    () -> nativeStore.query(
                        StorageQuery.where(BODY.eq("not indexed"))
                            .nativeOnly()
                    )
                )
                    .code()
            );
            assertThrows(
                StorageException.class,
                () -> nativeStore.insert(row("oversized", "1", "x".repeat(257), true))
            );
            assertEquals(9, nativeStore.count(StoragePredicate.all()));
            nativeStore.mutate(
                StorageId.of("a"),
                StorageMutation.builder().set(TEXT, "renamed").increment(N, 200).build()
            );
            assertEquals(
                1,
                nativeStore.count(
                    TEXT.textEquals("RENAMED", StoragePredicate.Case.INSENSITIVE),
                    QueryMode.REQUIRE_NATIVE
                )
            );
            assertEquals(
                0,
                nativeStore.count(
                    TEXT.textContains("%_", StoragePredicate.Case.SENSITIVE),
                    QueryMode.REQUIRE_NATIVE
                )
            );
            assertEquals(
                1,
                nativeStore.count(N.eq(new BigDecimal("100")), QueryMode.REQUIRE_NATIVE)
            );
            nativeStore.delete(StorageId.of("a"), OptionalLong.empty());
            assertEquals(0, nativeStore.count(TEXT.eq("renamed"), QueryMode.REQUIRE_NATIVE));
        }
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(
        named = "meteor.storage.largeFixture",
        matches = "true"
    )
    void nativeFilterWorksWhereFullRemoteScanExceedsByteBudget() {
        // 270 x 260k ASCII ~= 70.2 MB (over the remote 64 MiB fallback limit).
        String payload = "x".repeat(260_000);
        try (var store = open()) {
            for (int i = 0; i < 270; i++) {
                store.insert(
                    row("id" + i, Integer.toString(i), "small", true)
                        .with(BODY.key(), DataValue.string(payload))
                );
            }
            assertEquals(1, store.count(N.eq(new BigDecimal(123)), QueryMode.REQUIRE_NATIVE));
            assertEquals(
                StorageId.of("id123"),
                store.query(StorageQuery.where(N.eq(new BigDecimal(123))).nativeOnly())
                    .items()
                    .getFirst()
                    .id()
            );
            var residual = StorageQuery.where(
                StoragePredicate.and(N.eq(new BigDecimal(123)), BODY.eq(payload))
            );
            assertEquals(QueryPlan.NATIVE_CANDIDATES, store.queryPlan(residual));
            assertEquals(1, store.query(residual).items().size());
            assertEquals(
                StorageException.Code.CAPACITY,
                assertThrows(StorageException.class, () -> store.count(BODY.eq(payload)))
                    .code()
            );
        }
    }

    @Test
    void selectiveAndBroadEqualityPlansPreservePagination() {
        try (var store = open();
            var reference = new MemoryDocumentStore(schema, StorageLimits.defaults())) {
            for (int i = 0; i < 480; i++) {
                var row = row(
                    "id-" + i,
                    i % 2 == 0 ? "1" : "2",
                    i % 97 == 0 ? "needle" : "common",
                    true
                );
                store.insert(row);
                reference.insert(row);
            }
            // A small candidate set and a broadly matching key exercise both strategies.
            for (var predicate : List.of(
                TEXT.eq("needle"),
                TEXT.eq("common"),
                StoragePredicate.and(TEXT.eq("needle"), N.eq(BigDecimal.ONE))
            )) {
                for (int offset : new int[] { 0, 2, 10, 100 }) {
                    var q = StorageQuery.where(predicate)
                        .orderBy(N, StorageQuery.Direction.DESC)
                        .page(3, offset);
                    var expected = reference.query(q);
                    var actual = store.query(q.nativeOnly());
                    assertEquals(ids(expected), ids(actual));
                    assertEquals(expected.nextOffset(), actual.nextOffset());
                }
            }
        }
    }

    @Test
    void applicationTransactionsCommitRollbackAndRetireView() {
        try (var store = open()) {
            assertTrue(store.supportsTransactions());
            store.insert(row("a", "100", "a", true));
            store.insert(row("b", "0", "b", true));
            assertThrows(
                IllegalArgumentException.class,
                () -> store.inTransaction(
                    tx -> {
                        tx.mutate(
                            StorageId.of("a"),
                            StorageMutation.builder()
                                .increment(N, -40)
                                .build()
                        );
                        tx.mutate(
                            StorageId.of("b"),
                            StorageMutation.builder().increment(N, 40).build()
                        );
                        assertEquals(
                            1,
                            tx.count(
                                N.eq(new BigDecimal("40")),
                                QueryMode.REQUIRE_NATIVE
                            )
                        );
                        throw new IllegalArgumentException("rollback");
                    }
                )
            );
            assertEquals(
                100,
                N.read(store.find(StorageId.of("a")).orElseThrow().data()).intValueExact()
            );
            assertEquals(
                0,
                N.read(store.find(StorageId.of("b")).orElseThrow().data()).intValueExact()
            );
            DocumentStore expired = store.inTransaction(
                tx -> {
                    assertThrows(
                        StorageException.class,
                        () -> store.find(StorageId.of("a"))
                    );
                    tx.mutate(
                        StorageId.of("a"),
                        StorageMutation.builder().increment(N, -40).build()
                    );
                    tx.mutate(
                        StorageId.of("b"),
                        StorageMutation.builder().increment(N, 40).build()
                    );
                    return tx;
                }
            );
            assertThrows(StorageException.class, () -> expired.find(StorageId.of("a")));
            assertEquals(
                60,
                N.read(store.find(StorageId.of("a")).orElseThrow().data()).intValueExact()
            );
            assertEquals(
                40,
                N.read(store.find(StorageId.of("b")).orElseThrow().data()).intValueExact()
            );
        }
    }

    @Test
    void explicitOfflineRebuildPreservesRevisionAndPayload() throws Exception {
        long original;
        try (var store = open()) {
            original = store.insert(row("a", "10", "item", true)).current().orElseThrow().revision();
        }
        String prefix = "meteor_" + StorageEncoding.collectionKey(schema).substring(0, 40);
        try (var c = DriverManager.getConnection(url());
            var s = c.createStatement()) {
            s.executeUpdate("DELETE FROM " + prefix + "_fields");
            s.executeUpdate("DELETE FROM " + prefix + "_idxmeta");
        }
        assertEquals(
            StorageException.Code.UNSUPPORTED,
            assertThrows(StorageException.class, this::open).code()
        );
        try (var upgraded = SqliteStorage.connect(
            url(),
            null,
            null,
            schema,
            StorageLimits.defaults(),
            2,
            Duration.ofSeconds(5),
            ProjectionUpgrade.REBUILD_OFFLINE
        )) {
            assertEquals(1, upgraded.count(TEXT.eq("item"), QueryMode.REQUIRE_NATIVE));
            assertEquals(original, upgraded.find(StorageId.of("a")).orElseThrow().revision());
        }
        try (var store = open()) {
            assertEquals(1, store.count(TEXT.eq("item"), QueryMode.REQUIRE_NATIVE));
        }
    }
}
