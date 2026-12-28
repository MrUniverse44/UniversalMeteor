package me.blueslime.meteor.storage.mongodb;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.*;
import org.junit.jupiter.api.Test;

import com.mongodb.client.MongoClients;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.math.BigDecimal;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AdvancedStorageTest {
    private static final StorageField<String> ID = StorageField.id(Codecs.STRING);
    private static final StorageField<Integer> SCORE = StorageField.required("score", Codecs.INT);
    private static final StorageField<String> ORDER = StorageField.nullable("order", Codecs.STRING).indexed();
    private static final StorageField<List<String>> ALIASES = StorageField
        .required("aliases", Codecs.list(Codecs.STRING)).uniqueAlias();
    private static final StorageField<String> EMAIL = StorageField.nullable("email", Codecs.STRING).unique();

    private StorageSchema schema(String key) {
        return new StorageSchema(
            NamespacedKey.parse("test:" + key + "/" + UUID.randomUUID()),
            1,
            ID,
            List.of(SCORE, ORDER, ALIASES, EMAIL)
        );
    }

    private static DataValue.ObjectValue row(
        String id,
        int score,
        List<String> aliases,
        String email,
        Optional<String> order,
        boolean includeNull
    ) {
        var fields = new LinkedHashMap<String, DataValue>();
        fields.put("_id", DataValue.string(id));
        fields.put("score", DataValue.number(score));
        fields.put("aliases", Codecs.list(Codecs.STRING).encode(aliases));
        fields.put("email", email == null ? DataValue.nil() : DataValue.string(email));
        if (order.isPresent()) {
            fields.put("order", DataValue.string(order.get()));
        } else if (includeNull) {
            fields.put("order", DataValue.nil());
        }
        return DataValue.object(fields);
    }

    private String uri() {
        String uri = System.getenv("METEOR_TEST_MONGO_REPLICA_URI");
        assumeTrue(uri != null, "Dedicated Mongo replica fixture not configured");
        return uri;
    }

    private static StorageDocument find(DocumentStore store, String id) {
        return store.find(StorageId.of(id)).orElseThrow();
    }

    @Test
    void multiCollectionGroupAndUniqueBulk() {
        try (var source = MongoClients.create(uri());
            var a = MongoStorage.open(
                source,
                "meteor_fixture",
                schema("a"),
                StorageLimits.defaults(),
                MongoStorage.Mode.TRANSACTIONAL
            );
            var b = MongoStorage.open(
                source,
                "meteor_fixture",
                schema("b"),
                StorageLimits.defaults(),
                MongoStorage.Mode.TRANSACTIONAL
            )) {
            assertTrue(RemoteDocumentStore.supportsGroupTransaction(List.of(a, b)));
            a.insert(row("one", 100, List.of("Ñick", "alt"), "a@x", Optional.empty(), false));
            b.insert(row("two", 0, List.of("Ñick"), "a@x", Optional.empty(), true));
            assertThrows(
                IllegalArgumentException.class,
                () -> RemoteDocumentStore.groupTransaction(
                    List.of(a, b),
                    g -> {
                        g.view(a)
                            .mutate(
                                StorageId.of("one"),
                                StorageMutation.builder()
                                    .increment(SCORE, -30)
                                    .build()
                            );
                        g.view(b)
                            .mutate(
                                StorageId.of("two"),
                                StorageMutation.builder()
                                    .increment(SCORE, 30)
                                    .build()
                            );
                        throw new IllegalArgumentException("rollback");
                    }
                )
            );
            assertEquals(100, SCORE.read(find(a, "one").data()));
            assertEquals(0, SCORE.read(find(b, "two").data()));
            var retired = RemoteDocumentStore.groupTransaction(
                List.of(a, b),
                g -> {
                    assertThrows(
                        StorageException.class,
                        () -> a.find(StorageId.of("one"))
                    );
                    g.view(a)
                        .mutate(
                            StorageId.of("one"),
                            StorageMutation.builder()
                                .increment(SCORE, -30)
                                .build()
                        );
                    g.view(b)
                        .mutate(
                            StorageId.of("two"),
                            StorageMutation.builder()
                                .increment(SCORE, 30)
                                .build()
                        );
                    return g.view(b);
                }
            );
            assertEquals(70, SCORE.read(find(a, "one").data()));
            assertEquals(30, SCORE.read(find(b, "two").data()));
            assertThrows(StorageException.class, () -> retired.count(StoragePredicate.all()));
            assertEquals(
                StorageId.of("one"),
                a.lookupUnique(ALIASES, DataValue.string("ñICK")).orElseThrow().id()
            );
            assertEquals(
                StorageId.of("one"),
                a.lookupUnique(EMAIL, DataValue.string("a@x")).orElseThrow().id()
            );
            var ref = StorageReference.snapshot(a.schema(), find(a, "one"));
            assertTrue(a.resolve(ref).isPresent());
            assertThrows(IllegalArgumentException.class, () -> b.resolve(ref));
            assertEquals(
                StorageException.Code.CONSTRAINT,
                assertThrows(
                    StorageException.class,
                    () -> a.insert(
                        row(
                            "collision",
                            3,
                            List.of("ALT"),
                            "c@x",
                            Optional.empty(),
                            true
                        )
                    )
                )
                    .code()
            );
            var newRow = row("second", 99, List.of("other"), "b@x", Optional.of("z"), false);
            var third = row("third", 1, List.of("third"), null, Optional.empty(), true);
            assertTrue(
                a.batch(
                    new StorageBatch(
                        List.of(
                            new StorageBatch.Insert(newRow),
                            new StorageBatch.Insert(third)
                        )
                    )
                )
                    .committed()
            );
            var first = find(a, "one");
            var second = find(a, "second");
            var thirdDoc = find(a, "third");
            var swapped1 = first.data()
                .with("aliases", Codecs.list(Codecs.STRING).encode(List.of("other")));
            var swapped2 = second.data()
                .with(
                    "aliases",
                    Codecs.list(Codecs.STRING).encode(List.of("ñick", "alt"))
                );
            var batch = new StorageBatch(
                List.of(
                    new StorageBatch.Replace(swapped1, first.revision()),
                    new StorageBatch.Replace(swapped2, second.revision()),
                    new StorageBatch.Delete(thirdDoc.id(), thirdDoc.revision())
                )
            );
            assertTrue(a.batch(batch).committed());
            assertTrue(a.resolve(ref).isEmpty());
            assertEquals(
                StorageId.of("second"),
                a.lookupUnique(ALIASES, DataValue.string("ÑICK")).orElseThrow().id()
            );
            assertEquals(
                StorageId.of("one"),
                a.lookupUnique(ALIASES, DataValue.string("other")).orElseThrow().id()
            );
            assertTrue(a.find(thirdDoc.id()).isEmpty());
            var conflict = a.batch(
                new StorageBatch(
                    List.of(
                        new StorageBatch.Insert(third),
                        new StorageBatch.Replace(
                            first.data(),
                            first.revision()
                        )
                    )
                )
            );
            assertFalse(conflict.committed());
            assertEquals(1, conflict.conflictIndex().orElseThrow());
            assertTrue(a.find(thirdDoc.id()).isEmpty());
            assertThrows(
                StorageException.class,
                () -> a.batch(
                    new StorageBatch(
                        List.of(
                            new StorageBatch.Insert(third),
                            new StorageBatch.Insert(
                                row(
                                    "fourth",
                                    0,
                                    List.of("OTHER"),
                                    null,
                                    Optional.empty(),
                                    false
                                )
                            )
                        )
                    )
                )
            );
            assertTrue(a.find(thirdDoc.id()).isEmpty());
        }
    }

    @Test
    void compoundCursorMissingNullAndMixedDirections() {
        try (var source = MongoClients.create(uri());
            var store = MongoStorage.open(
                source,
                "meteor_fixture",
                schema("cursor"),
                StorageLimits.defaults(),
                MongoStorage.Mode.TRANSACTIONAL
            )) {
            for (int i = 0; i < 30; i++) {
                store.insert(
                    row(
                        "id" + i,
                        i % 3,
                        List.of(),
                        null,
                        i % 3 == 0 ? Optional.of("z" + (i % 4)) : Optional.empty(),
                        i % 3 == 1
                    )
                );
            }
            var base = StorageQuery.all()
                .orderBy(SCORE, StorageQuery.Direction.DESC)
                .orderBy(ORDER, StorageQuery.Direction.ASC);
            var expected = store.query(base.page(100, 0).nativeOnly()).items().stream()
                .map(StorageDocument::id)
                .toList();
            var actual = new ArrayList<StorageId>();
            var q = base.page(4, 0).nativeOnly();
            for (;;) {
                var page = store.query(q);
                actual.addAll(page.items().stream().map(StorageDocument::id).toList());
                if (page.nextCursor().isEmpty()) {
                    break;
                }
                q = q.after(page.nextCursor().get());
            }
            assertEquals(expected, actual);
            assertEquals(30, new HashSet<>(actual).size());
        }
    }

    @Test
    void indexedLiteralPathsAndArrayMembership() {
        var profile = StorageField.required("profile", Codecs.OBJECT)
            .indexPath("address", "city")
            .indexPath("stats", "win.count");
        var tags = StorageField.required("tags", Codecs.list(Codecs.VALUE)).indexElements();
        var schema = new StorageSchema(
            NamespacedKey.parse("test:children/" + UUID.randomUUID()),
            1,
            StorageField.id(Codecs.STRING),
            List.of(profile, tags)
        );
        var city = StoragePath.of("profile", "address", "city");
        var number = StoragePath.of("profile", "stats", "win.count");
        var red = DataValue.string("red");
        var one = DataValue.number(1);
        var nil = DataValue.nil();
        try (var source = MongoClients.create(uri());
            var store = MongoStorage.open(
                source,
                "meteor_fixture",
                schema,
                StorageLimits.defaults(),
                MongoStorage.Mode.TRANSACTIONAL
            );
            var reference = new MemoryDocumentStore(schema)) {
            var decimal = DataValue.number(new BigDecimal("-1.01"));
            var stats = DataValue.object(Map.of("win.count", decimal));
            var rows = List.of(
                DataValue.object(
                    Map.of(
                        "_id",
                        DataValue.string("a"),
                        "profile",
                        DataValue.object(
                            Map.of(
                                "address",
                                DataValue.object(
                                    Map.of(
                                        "city",
                                        DataValue.string(
                                            "Ñandú"
                                        )
                                    )
                                ),
                                "stats",
                                stats
                            )
                        ),
                        "tags",
                        DataValue.array(List.of(red, red, one, nil))
                    )
                ),
                DataValue.object(
                    Map.of(
                        "_id",
                        DataValue.string("b"),
                        "profile",
                        DataValue.object(
                            Map.of(
                                "address",
                                DataValue.object(Map.of("city", nil))
                            )
                        ),
                        "tags",
                        DataValue.array(List.of(DataValue.string("blue")))
                    )
                ),
                DataValue.object(
                    Map.of(
                        "_id",
                        DataValue.string("c"),
                        "profile",
                        DataValue.object(
                            Map.of(
                                "address",
                                DataValue.string("not an object")
                            )
                        ),
                        "tags",
                        DataValue.array(List.of())
                    )
                ),
                DataValue.object(
                    Map.of(
                        "_id",
                        DataValue.string("d"),
                        "profile",
                        DataValue.object(
                            Map.of(
                                "address",
                                DataValue.object(
                                    Map.of(
                                        "city",
                                        DataValue.string(
                                            "ñANDÚ"
                                        )
                                    )
                                )
                            )
                        ),
                        "tags",
                        DataValue.array(
                            List.of(
                                DataValue.number(
                                    new BigDecimal("1.0")
                                )
                            )
                        )
                    )
                )
            );
            for (var row : rows) {
                store.insert(row);
                reference.insert(row);
            }
            var predicates = List.of(
                city.exists(true),
                city.exists(false),
                city.eq(nil),
                city.eq(DataValue.string("Ñandú")),
                city.text(
                    StoragePredicate.TextMatch.STARTS_WITH,
                    "ÑA",
                    StoragePredicate.Case.INSENSITIVE
                ),
                number.compare(StoragePredicate.Operator.LTE, DataValue.number(-1)),
                number.eq(decimal),
                new StoragePredicate.Contains(tags.key(), red),
                new StoragePredicate.Contains(tags.key(), one),
                new StoragePredicate.Contains(tags.key(), nil)
            );
            for (var p : predicates) {
                assertEquals(QueryPlan.NATIVE, store.countPlan(p), p.toString());
                assertEquals(
                    reference.count(p),
                    store.count(p, QueryMode.REQUIRE_NATIVE),
                    p.toString()
                );
                var q = StorageQuery.where(p).page(2, 0);
                assertEquals(QueryPlan.NATIVE, store.queryPlan(q), p.toString());
                assertEquals(
                    reference.query(q).items().stream().map(StorageDocument::id).toList(),
                    store.query(q.nativeOnly()).items().stream()
                        .map(StorageDocument::id)
                        .toList(),
                    p.toString()
                );
            }
            var change = StorageMutation.builder()
                .set(city, DataValue.string("Quito"))
                .removeValue(tags, red)
                .addUnique(tags, DataValue.string("green"))
                .build();
            store.mutate(StorageId.of("a"), change);
            reference.mutate(StorageId.of("a"), change);
            for (var p : List.of(
                city.eq(DataValue.string("Ñandú")),
                city.eq(DataValue.string("Quito")),
                new StoragePredicate.Contains(tags.key(), red),
                new StoragePredicate.Contains(tags.key(), DataValue.string("green"))
            )) {
                assertEquals(reference.count(p), store.count(p, QueryMode.REQUIRE_NATIVE));
            }
            store.delete(StorageId.of("a"), OptionalLong.empty());
            reference.delete(StorageId.of("a"), OptionalLong.empty());
            assertEquals(
                reference.count(new StoragePredicate.Contains(tags.key(), one)),
                store.count(
                    new StoragePredicate.Contains(tags.key(), one),
                    QueryMode.REQUIRE_NATIVE
                )
            );
        }
    }
}
