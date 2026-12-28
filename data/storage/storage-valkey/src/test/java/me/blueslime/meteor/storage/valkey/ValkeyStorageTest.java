package me.blueslime.meteor.storage.valkey;

import me.blueslime.meteor.valkey.client.ValkeyClient;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.*;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.time.Duration;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ValkeyStorageTest {
    @Test
    void nativeValkey() throws Exception {
        String port = System.getenv("METEOR_TEST_VALKEY_PORT");
        assumeTrue(port != null, "Dedicated Valkey fixture not configured");
        var config = new ValkeyClient.Config(
            "127.0.0.1",
            Integer.parseInt(port),
            null,
            null,
            0,
            false,
            4,
            Duration.ofSeconds(3)
        );
        var n = StorageField.required("n", Codecs.INT);
        var schema = new StorageSchema(
            NamespacedKey.parse("test:valkey/" + UUID.randomUUID()),
            1,
            StorageField.id(Codecs.STRING),
            List.of(n)
        );
        var limits = new StorageLimits(1, 20, 64, 32, 64, SerializationLimits.DEFAULT);
        var value = DataValue.object(Map.of("_id", DataValue.string("a"), "n", DataValue.number(1)));
        long prior;
        try (var a = ValkeyStorage.connect(config, "meteor-test", schema, limits);
            var b = ValkeyStorage.connect(config, "meteor-test", schema, limits)) {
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
            assertEquals(1, a.query(StorageQuery.all().page(20, 0)).items().size());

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
        try (var store = ValkeyStorage.connect(config, "meteor-test", schema, limits)) {
            assertEquals(1, n.read(store.find(StorageId.of("a")).orElseThrow().data()));
            assertEquals(
                StorageResult.Status.CONFLICT,
                store.delete(StorageId.of("a"), OptionalLong.of(prior)).status()
            );
        }
    }
}
