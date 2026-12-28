package me.blueslime.meteor.storage.mongodb;

import com.mongodb.client.MongoClients;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.*;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class MongoNativeQueryTest {
    private static final StorageField<String> ID = StorageField.id(Codecs.STRING);
    private static final StorageField<BigDecimal> N = StorageField.required("amount", Codecs.DECIMAL).indexed();
    private static final StorageField<String> TEXT = StorageField.nullable("display.name", Codecs.STRING).secondary();

    private static DataValue.ObjectValue row(
        String id,
        String amount,
        String text,
        boolean present
    ) {
        var row = new LinkedHashMap<String, DataValue>();
        row.put("_id", DataValue.string(id));
        row.put(N.key(), DataValue.number(new BigDecimal(amount)));
        if (present) {
            row.put(TEXT.key(), text == null ? DataValue.nil() : DataValue.string(text));
        }
        return DataValue.object(row);
    }

    private void test(String uri, MongoStorage.Mode mode) {
        assumeTrue(uri != null, "Dedicated Mongo fixture not configured");
        var schema = new StorageSchema(
            NamespacedKey.parse("test:native-query/" + UUID.randomUUID()),
            1,
            ID,
            List.of(N, TEXT)
        );
        try (var client = MongoClients.create(uri);
            var nativeStore = MongoStorage.open(
                client,
                "meteor_fixture",
                schema,
                StorageLimits.defaults(),
                mode
            );
            var reference = new MemoryDocumentStore(schema)) {
            for (var r : List.of(
                row("a", "-100", "Ñandú %_ x", true),
                row("b", "-1.01", "ñANDÚ", true),
                row("c", "0", "", true),
                row("d", "1.001", "İstanbul", true),
                row("e", "1.01", "foo\\bar", true),
                row("f", "1e100", null, true),
                row("g", "-1e-100", null, false),
                row("h", "1.001", "z😀", true),
                row("i", "1.001", "z\uE000", true)
            )) {
                nativeStore.insert(r);
                reference.insert(r);
            }
            var predicates = List.of(
                StoragePredicate.all(),
                N.gt(new BigDecimal("-1.01")),
                N.lt(BigDecimal.ZERO),
                N.eq(new BigDecimal("1.0010")),
                N.ne(new BigDecimal("1.001")),
                N.in(List.of(BigDecimal.ZERO, new BigDecimal("1.01"))),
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
                StoragePredicate.or(TEXT.missing(), N.gt(new BigDecimal(1000)))
            );
            for (var p : predicates) {
                assertEquals(QueryPlan.NATIVE, nativeStore.countPlan(p), p.toString());
                assertEquals(
                    reference.count(p),
                    nativeStore.count(p, QueryMode.REQUIRE_NATIVE),
                    p.toString()
                );
                var q = StorageQuery.where(p)
                    .orderBy(N, StorageQuery.Direction.DESC)
                    .orderBy(TEXT, StorageQuery.Direction.ASC);
                for (int offset = 0; offset < 10; offset += 2) {
                    var page = q.page(2, offset);
                    var expected = reference.query(page);
                    var actual = nativeStore.query(page.nativeOnly());
                    assertEquals(
                        expected.items().stream().map(StorageDocument::id).toList(),
                        actual.items().stream().map(StorageDocument::id).toList(),
                        page.toString()
                    );
                    assertEquals(expected.nextOffset(), actual.nextOffset());
                }
            }
            assertThrows(
                StorageException.class,
                () -> nativeStore.insert(row("oversized", "0", "x".repeat(257), true))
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
                1,
                nativeStore.count(N.eq(new BigDecimal("100")), QueryMode.REQUIRE_NATIVE)
            );
            nativeStore.delete(StorageId.of("a"), OptionalLong.empty());
            assertEquals(0, nativeStore.count(TEXT.eq("renamed"), QueryMode.REQUIRE_NATIVE));
            if (mode == MongoStorage.Mode.TRANSACTIONAL) {
                assertTrue(nativeStore.supportsTransactions());
                assertThrows(
                    IllegalArgumentException.class,
                    () -> nativeStore.inTransaction(
                        tx -> {
                            tx.mutate(
                                StorageId.of("b"),
                                StorageMutation.builder()
                                    .set(TEXT, "changed")
                                    .build()
                            );
                            tx.mutate(
                                StorageId.of("c"),
                                StorageMutation.builder()
                                    .set(TEXT, "changed")
                                    .build()
                            );
                            assertEquals(
                                2,
                                tx.count(
                                    TEXT.eq("changed"),
                                    QueryMode.REQUIRE_NATIVE
                                )
                            );
                            throw new IllegalArgumentException("rollback");
                        }
                    )
                );
                assertEquals(0, nativeStore.count(TEXT.eq("changed"), QueryMode.REQUIRE_NATIVE));
                var retired = nativeStore.inTransaction(
                    tx -> {
                        assertThrows(
                            StorageException.class,
                            () -> nativeStore.find(StorageId.of("b"))
                        );
                        tx.mutate(
                            StorageId.of("d"),
                            StorageMutation.builder().set(TEXT, "changed").build()
                        );
                        tx.mutate(
                            StorageId.of("e"),
                            StorageMutation.builder().set(TEXT, "changed").build()
                        );
                        return tx;
                    }
                );
                assertEquals(2, nativeStore.count(TEXT.eq("changed"), QueryMode.REQUIRE_NATIVE));
                assertThrows(StorageException.class, () -> retired.find(StorageId.of("d")));
            } else {
                assertFalse(nativeStore.supportsTransactions());
                assertThrows(StorageException.class, () -> nativeStore.inTransaction(tx -> null));
            }
            // Simulate pre-projection v4 data. Keep physical payload/revision and rebuild
            // explicitly.
            var collection = client.getDatabase("meteor_fixture")
                .getCollection("meteor_" + StorageEncoding.collectionKey(schema));
            collection.updateMany(
                new Document("_id", new Document("$ne", "__meteor_metadata__")),
                new Document("$unset", new Document("q", ""))
            );
            collection.updateOne(
                new Document("_id", "__meteor_metadata__"),
                new Document("$unset", new Document("projection", ""))
            );
            assertEquals(
                StorageException.Code.UNSUPPORTED,
                assertThrows(
                    StorageException.class,
                    () -> MongoStorage.open(
                        client,
                        "meteor_fixture",
                        schema,
                        StorageLimits.defaults(),
                        mode
                    )
                )
                    .code()
            );
            try (var rebuilt = MongoStorage.open(
                client,
                "meteor_fixture",
                schema,
                StorageLimits.defaults(),
                mode,
                ProjectionUpgrade.REBUILD_OFFLINE
            )) {
                assertEquals(1, rebuilt.count(TEXT.eq("ñANDÚ"), QueryMode.REQUIRE_NATIVE));
            }
        }
    }

    @Test
    void standaloneNativeQueries() {
        test(System.getenv("METEOR_TEST_MONGO_URI"), MongoStorage.Mode.STANDALONE);
    }

    @Test
    void transactionalNativeQueries() {
        test(System.getenv("METEOR_TEST_MONGO_REPLICA_URI"), MongoStorage.Mode.TRANSACTIONAL);
    }
}
