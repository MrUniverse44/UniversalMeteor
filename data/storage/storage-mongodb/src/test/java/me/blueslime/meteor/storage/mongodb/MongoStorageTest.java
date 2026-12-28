package me.blueslime.meteor.storage.mongodb;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.*;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class MongoStorageTest {
    void exercise(String uri, MongoStorage.Mode mode) throws Exception {
        assumeTrue(uri != null, "Dedicated Mongo fixture not configured");
        var n = StorageField.required("n", Codecs.INT);
        var schema = new StorageSchema(
            NamespacedKey.parse("test:mongo/" + UUID.randomUUID()),
            1,
            StorageField.id(Codecs.STRING),
            List.of(n)
        );
        var limits = new StorageLimits(1, 20, 64, 32, 64, SerializationLimits.DEFAULT);
        var value = DataValue.object(Map.of("_id", DataValue.string("a"), "n", DataValue.number(1)));
        long prior;
        try (var a = MongoStorage.connect(uri, "meteor_fixture", schema, limits, mode);
            var b = MongoStorage.connect(uri, "meteor_fixture", schema, limits, mode)) {
            prior = a.insert(value).current().orElseThrow().revision();
            assertEquals(StorageResult.Status.CONFLICT, b.insert(value).status());
            assertEquals(
                StorageException.Code.CAPACITY,
                assertThrows(
                    StorageException.class,
                    () -> a.insert(
                        DataValue.object(
                            Map.of(
                                "_id",
                                DataValue.string("b"),
                                "n",
                                DataValue.number(0)
                            )
                        )
                    )
                )
                    .code()
            );
            assertTrue(
                b.mutate(StorageId.of("a"), StorageMutation.builder().increment(n, 1).build())
                    .applied()
            );
            assertEquals(2, n.read(a.find(StorageId.of("a")).orElseThrow().data()));
            assertEquals(1, a.count(StoragePredicate.all()));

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
            assertEquals(26, n.read(a.find(StorageId.of("a")).orElseThrow().data()));
            assertEquals(1, b.count(StorageField.id(Codecs.STRING).eq("a")));
            assertTrue(a.delete(StorageId.of("a"), OptionalLong.empty()).applied());
            assertTrue(b.insert(value).current().orElseThrow().revision() > prior);
        }
        try (var store = MongoStorage.connect(uri, "meteor_fixture", schema, limits, mode)) {
            assertEquals(1, n.read(store.find(StorageId.of("a")).orElseThrow().data()));
            assertEquals(
                StorageResult.Status.CONFLICT,
                store.delete(StorageId.of("a"), OptionalLong.of(prior)).status()
            );
        }
    }

    @Test
    void standalone() throws Exception {
        exercise(System.getenv("METEOR_TEST_MONGO_URI"), MongoStorage.Mode.STANDALONE);
    }

    @Test
    void transactional() throws Exception {
        exercise(System.getenv("METEOR_TEST_MONGO_REPLICA_URI"), MongoStorage.Mode.TRANSACTIONAL);
    }
}
