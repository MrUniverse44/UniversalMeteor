package me.blueslime.meteor.storage.valkey;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.*;
import me.blueslime.meteor.valkey.client.ValkeyClient;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ValkeyIndexTest {
    @Test
    void exactLexRangesAliasAndCandidates() {
        String port = System.getenv("METEOR_TEST_VALKEY_PORT");
        assumeTrue(port != null, "Dedicated Valkey fixture not configured");
        var id = StorageField.id(Codecs.STRING);
        var n = StorageField.required("n", Codecs.DECIMAL).indexed();
        var text = StorageField.nullable("text", Codecs.STRING).indexed();
        var aliases = StorageField.required("aliases", Codecs.list(Codecs.STRING)).uniqueAlias();
        var schema = new StorageSchema(
            NamespacedKey.parse("test:valkey-lex/" + UUID.randomUUID()),
            1,
            id,
            List.of(n, text, aliases)
        );
        var cfg = new ValkeyClient.Config(
            "127.0.0.1",
            Integer.parseInt(port),
            null,
            null,
            0,
            false,
            3,
            Duration.ofSeconds(3)
        );
        try (var client = ValkeyClient.connect(cfg);
            var store = ValkeyStorage.open(
                client,
                "meteor-test",
                schema,
                StorageLimits.defaults()
            );
            var reference = new MemoryDocumentStore(schema)) {
            var nums = List.of("-100", "-1.001", "0", "1.001", "1e50", "1.01", "1.001", "-1e-100");
            for (int i = 0; i < nums.size(); i++) {
                var values = new LinkedHashMap<String, DataValue>();
                values.put("_id", DataValue.string("id" + i));
                values.put("n", DataValue.number(new java.math.BigDecimal(nums.get(i))));
                values.put("aliases", Codecs.list(Codecs.STRING).encode(List.of("alias-" + i)));
                if (i % 3 == 0) {
                    values.put("text", DataValue.string("Ñandú-" + i));
                } else if (i % 3 == 1) {
                    values.put("text", DataValue.nil());
                }
                var row = DataValue.object(values);
                store.insert(row);
                reference.insert(row);
            }
            var zero = java.math.BigDecimal.ZERO;
            for (var p : List.of(
                n.eq(zero),
                n.ne(zero),
                n.gt(zero),
                n.gte(zero),
                n.lt(zero),
                n.lte(zero),
                n.in(List.of(zero, new java.math.BigDecimal("1.001"), zero)),
                text.exists(),
                text.missing(),
                text.isNull(),
                text.startsWith("ÑA", StoragePredicate.Case.INSENSITIVE),
                text.textEquals("ñANDÚ-0", StoragePredicate.Case.INSENSITIVE)
            )) {
                assertEquals(QueryPlan.NATIVE, store.countPlan(p));
                assertEquals(
                    reference.count(p),
                    store.count(p, QueryMode.REQUIRE_NATIVE),
                    p.toString()
                );
                var q = StorageQuery.where(p).orderBy(n, StorageQuery.Direction.DESC).page(3, 0);
                assertEquals(QueryPlan.NATIVE_CANDIDATES, store.queryPlan(q));
                assertEquals(
                    reference.query(q).items().stream().map(StorageDocument::id).toList(),
                    store.query(q).items().stream().map(StorageDocument::id).toList(),
                    p.toString()
                );
                assertThrows(StorageException.class, () -> store.query(q.nativeOnly()));
            }
            var alias = store.lookupUnique(aliases, DataValue.string("ALIAS-3")).orElseThrow();
            assertEquals(StorageId.of("id3"), alias.id());
            assertEquals(
                StorageException.Code.CONSTRAINT,
                assertThrows(
                    StorageException.class,
                    () -> store.mutate(
                        StorageId.of("id2"),
                        StorageMutation.builder()
                            .set(aliases, List.of("alias-3"))
                            .build()
                    )
                )
                    .code()
            );
            store.mutate(
                StorageId.of("id3"),
                StorageMutation.builder().set(aliases, List.of("new")).build()
            );
            assertTrue(store.lookupUnique(aliases, DataValue.string("alias-3")).isEmpty());
            assertTrue(store.lookupUnique(aliases, DataValue.string("NEW")).isPresent());
            store.delete(StorageId.of("id3"), OptionalLong.empty());
            assertTrue(store.lookupUnique(aliases, DataValue.string("new")).isEmpty());
            // Old format or interrupted metadata: reopen must refuse until explicit offline
            // rebuild.
            String meta = "meteor-test:{" + StorageEncoding.collectionKey(schema) + "}:meta";
            client.execute(j -> j.hdel(meta, "projection"));
            assertEquals(
                StorageException.Code.UNSUPPORTED,
                assertThrows(
                    StorageException.class,
                    () -> ValkeyStorage.open(
                        client,
                        "meteor-test",
                        schema,
                        StorageLimits.defaults()
                    )
                )
                    .code()
            );
            try (var rebuilt = ValkeyStorage.open(
                client,
                "meteor-test",
                schema,
                StorageLimits.defaults(),
                ProjectionUpgrade.REBUILD_OFFLINE
            )) {
                assertEquals(7, rebuilt.count(StoragePredicate.all()));
                assertEquals(1, rebuilt.count(n.eq(zero), QueryMode.REQUIRE_NATIVE));
            }
        }
    }

    @Test
    void indexedLiteralPathsAndArrayMembership() {
        String port = System.getenv("METEOR_TEST_VALKEY_PORT");
        assumeTrue(port != null, "Dedicated Valkey fixture not configured");
        var cfg = new ValkeyClient.Config(
            "127.0.0.1",
            Integer.parseInt(port),
            null,
            null,
            0,
            false,
            3,
            Duration.ofSeconds(3)
        );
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
        try (var client = ValkeyClient.connect(cfg);
            var store = ValkeyStorage.open(
                client,
                "meteor-test",
                schema,
                StorageLimits.defaults()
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
                assertEquals(QueryPlan.NATIVE_CANDIDATES, store.queryPlan(q), p.toString());
                assertEquals(
                    reference.query(q).items().stream().map(StorageDocument::id).toList(),
                    store.query(q).items().stream().map(StorageDocument::id).toList(),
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
