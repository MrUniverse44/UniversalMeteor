package me.blueslime.meteor.storage.postgresql;

import org.junit.jupiter.api.Test;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.*;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import java.time.Duration;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PostgreSqlStorageTest {
    @Test
    void nativeDialect() throws Exception {
        String url = System.getenv("METEOR_TEST_POSTGRESQL_URL");
        assumeTrue(url != null, "Dedicated postgresql fixture not configured");
        var n = StorageField.required("n", Codecs.INT);
        var schema = new StorageSchema(
            NamespacedKey.parse("test:postgresql/" + UUID.randomUUID()),
            1,
            StorageField.id(Codecs.STRING),
            List.of(n)
        );
        var limits = new StorageLimits(2, 20, 64, 32, 64, SerializationLimits.DEFAULT);
        var row = DataValue.object(Map.of("_id", DataValue.string("a"), "n", DataValue.number(5)));
        String user = System.getenv("METEOR_TEST_POSTGRESQL_USER"),
            password = System.getenv("METEOR_TEST_POSTGRESQL_PASSWORD");
        long rev;
        try (var a = PostgreSqlStorage.connect(
            url,
            user,
            password,
            schema,
            limits,
            2,
            Duration.ofSeconds(5)
        );
            var b = PostgreSqlStorage.connect(
                url,
                user,
                password,
                schema,
                limits,
                2,
                Duration.ofSeconds(5)
            )) {
            rev = a.insert(row).current().orElseThrow().revision();
            assertEquals(StorageResult.Status.CONFLICT, b.insert(row).status());
            assertTrue(
                b.mutate(
                    StorageId.of("a"),
                    StorageMutation.builder()
                        .expectRevision(rev)
                        .increment(n, 2)
                        .build()
                )
                    .applied()
            );
            assertEquals(7, n.read(a.find(StorageId.of("a")).orElseThrow().data()));
            assertEquals(1, a.query(StorageQuery.all().page(20, 0)).items().size());
            assertEquals(
                StorageResult.Status.CONFLICT,
                a.delete(StorageId.of("a"), OptionalLong.of(rev)).status()
            );
            try (var tasks = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                var jobs = new ArrayList<java.util.concurrent.Future<?>>();
                for (int i = 0; i < 4; i++) {
                    var store = i % 2 == 0 ? a : b;
                    jobs.add(
                        tasks.submit(
                            () -> {
                                for (int k = 0; k < 6; k++) {
                                    assertTrue(
                                        store.mutate(
                                            StorageId.of("a"),
                                            StorageMutation.builder()
                                                .increment(n, 1)
                                                .build()
                                        )
                                            .applied()
                                    );
                                }
                            }
                        )
                    );
                }
                for (var job : jobs) {
                    job.get(30, java.util.concurrent.TimeUnit.SECONDS);
                }
            }
            assertEquals(31, n.read(a.find(StorageId.of("a")).orElseThrow().data()));
            assertEquals(1, b.count(StorageField.id(Codecs.STRING).eq("a")));
        }
        try (var a = PostgreSqlStorage.connect(
            url,
            user,
            password,
            schema,
            limits,
            2,
            Duration.ofSeconds(5)
        )) {
            assertEquals(31, n.read(a.find(StorageId.of("a")).orElseThrow().data()));
        }
    }

    @Test
    void indexedTextAndApplicationTransaction() {
        String url = System.getenv("METEOR_TEST_POSTGRESQL_URL");
        assumeTrue(url != null, "Dedicated fixture not configured");
        String user = System.getenv("METEOR_TEST_POSTGRESQL_USER"),
            password = System.getenv("METEOR_TEST_POSTGRESQL_PASSWORD");
        var n = StorageField.required("n", Codecs.DECIMAL).indexed();
        var t = StorageField.required("alias", Codecs.STRING).secondary();
        var schema = new StorageSchema(
            NamespacedKey.parse("test:postgresql/" + UUID.randomUUID()),
            1,
            StorageField.id(Codecs.STRING),
            List.of(n, t)
        );
        try (var store = PostgreSqlStorage.connect(
            url,
            user,
            password,
            schema,
            StorageLimits.defaults(),
            3,
            Duration.ofSeconds(5)
        )) {
            store.insert(
                DataValue.object(
                    Map.of(
                        "_id",
                        DataValue.string("a"),
                        "n",
                        DataValue.number(new java.math.BigDecimal("-1.01")),
                        "alias",
                        DataValue.string("Ñandú %_")
                    )
                )
            );
            store.insert(
                DataValue.object(
                    Map.of(
                        "_id",
                        DataValue.string("b"),
                        "n",
                        DataValue.number(
                            new java.math.BigDecimal(
                                "1.0000000000000000000000000001"
                            )
                        ),
                        "alias",
                        DataValue.string("ñANDÚ")
                    )
                )
            );
            assertEquals(
                QueryPlan.NATIVE,
                store.countPlan(t.startsWith("ÑA", StoragePredicate.Case.INSENSITIVE))
            );
            assertEquals(
                2,
                store.count(
                    t.startsWith("ÑA", StoragePredicate.Case.INSENSITIVE),
                    QueryMode.REQUIRE_NATIVE
                )
            );
            assertEquals(
                1,
                store.count(
                    t.endsWith("%_", StoragePredicate.Case.SENSITIVE),
                    QueryMode.REQUIRE_NATIVE
                )
            );
            assertEquals(
                1,
                store.count(
                    t.textEquals("ÑANDÚ", StoragePredicate.Case.INSENSITIVE),
                    QueryMode.REQUIRE_NATIVE
                )
            );
            assertEquals(
                1,
                store.count(
                    t.textContains("%_", StoragePredicate.Case.SENSITIVE),
                    QueryMode.REQUIRE_NATIVE
                )
            );
            var page = store.query(
                StorageQuery.all()
                    .orderBy(n, StorageQuery.Direction.DESC)
                    .page(1, 0)
                    .nativeOnly()
            );
            assertEquals(StorageId.of("b"), page.items().getFirst().id());
            assertEquals(1, page.nextOffset().orElseThrow());
            assertThrows(
                IllegalArgumentException.class,
                () -> store.inTransaction(
                    tx -> {
                        tx.mutate(
                            StorageId.of("a"),
                            StorageMutation.builder()
                                .set(t, "changed")
                                .build()
                        );
                        tx.mutate(
                            StorageId.of("b"),
                            StorageMutation.builder()
                                .set(t, "changed")
                                .build()
                        );
                        assertEquals(
                            2,
                            tx.count(
                                t.eq("changed"),
                                QueryMode.REQUIRE_NATIVE
                            )
                        );
                        throw new IllegalArgumentException("rollback");
                    }
                )
            );
            assertEquals(0, store.count(t.eq("changed"), QueryMode.REQUIRE_NATIVE));
            store.inTransaction(
                tx -> {
                    tx.mutate(
                        StorageId.of("a"),
                        StorageMutation.builder().set(t, "changed").build()
                    );
                    tx.mutate(
                        StorageId.of("b"),
                        StorageMutation.builder().set(t, "changed").build()
                    );
                    return null;
                }
            );
            assertEquals(2, store.count(t.eq("changed"), QueryMode.REQUIRE_NATIVE));
        }
    }
}
