package me.blueslime.meteor.storage.sqlite;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.*;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class SqliteStorageTest {
    @TempDir
    Path dir;
    static final StorageField<String> ID = StorageField.id(Codecs.STRING);
    static final StorageField<Integer> N = StorageField.required("number", Codecs.INT);
    final StorageSchema schema = new StorageSchema(NamespacedKey.parse("test:sqlite"), 1, ID, List.of(N));
    final StorageLimits limits = new StorageLimits(3, 100, 64, 32, 64, SerializationLimits.DEFAULT);

    DataValue.ObjectValue row(String id, int n) {
        return DataValue.object(Map.of("_id", DataValue.string(id), "number", DataValue.number(n)));
    }

    DocumentStore open() {
        return SqliteStorage.connect(
            "jdbc:sqlite:" + dir.resolve("store.db"),
            null,
            null,
            schema,
            limits,
            2,
            Duration.ofSeconds(5)
        );
    }

    @Test
    void durableCasAndCapacity() {
        long old;
        try (var a = open();
            var b = open()) {
            old = a.insert(row("a", 1)).current().orElseThrow().revision();
            assertEquals(StorageResult.Status.CONFLICT, b.insert(row("a", 2)).status());
            assertEquals(StorageResult.Status.NO_CHANGE, b.upsert(row("a", 1)).status());
            assertEquals(
                StorageResult.Status.CONDITION_FAILED,
                b.mutate(
                    StorageId.of("a"),
                    StorageMutation.builder()
                        .when(N.gt(10))
                        .increment(N, 1)
                        .build()
                )
                    .status()
            );
            assertTrue(
                b.mutate(
                    StorageId.of("a"),
                    StorageMutation.builder()
                        .expectRevision(old)
                        .increment(N, 2)
                        .build()
                )
                    .applied()
            );
            assertEquals(
                StorageResult.Status.CONFLICT,
                a.replace(row("a", 20), OptionalLong.of(old)).status()
            );
            a.insert(row("b", 2));
            a.insert(row("c", 2));
            assertEquals(
                StorageException.Code.CAPACITY,
                assertThrows(StorageException.class, () -> b.insert(row("d", 1))).code()
            );
            assertEquals(
                "b",
                b.query(
                    StorageQuery.where(N.gte(2))
                        .orderBy(N, StorageQuery.Direction.ASC)
                        .page(1, 0)
                )
                    .items()
                    .getFirst()
                    .id()
                    .value() instanceof DataValue.StringValue v
                        ? v.value()
                        : ""
            );
            assertTrue(a.delete(StorageId.of("a"), OptionalLong.empty()).applied());
            long replacement = b.insert(row("a", 9)).current().orElseThrow().revision();
            assertTrue(replacement > old);
            assertEquals(
                StorageResult.Status.CONFLICT,
                a.delete(StorageId.of("a"), OptionalLong.of(old)).status()
            );
        }
        try (var reopened = open()) {
            assertEquals(3, reopened.count(StoragePredicate.all()));
            assertEquals(9, N.read(reopened.find(StorageId.of("a")).orElseThrow().data()));
        }
    }

    @Test
    void concurrentWriters() throws Exception {
        try (var a = open();
            var b = open();
            var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            a.insert(row("a", 0));
            var tasks = new ArrayList<Future<?>>();
            for (int i = 0; i < 6; i++) {
                var chosen = i % 2 == 0 ? a : b;
                tasks.add(
                    threads.submit(
                        () -> {
                            for (int j = 0; j < 12; j++) {
                                assertTrue(
                                    chosen.mutate(
                                        StorageId.of("a"),
                                        StorageMutation.builder()
                                            .increment(N, 1)
                                            .build()
                                    )
                                        .applied()
                                );
                            }
                        }
                    )
                );
            }
            for (var t : tasks) {
                t.get(30, TimeUnit.SECONDS);
            }
            assertEquals(72, N.read(a.find(StorageId.of("a")).orElseThrow().data()));
        }
    }

    record Counter(
        String id,
        int number
    ) {}

    @Test
    void typedVirtualRepository() throws Exception {
        var codec = me.blueslime.meteor.storage.codec.StorageCodecs.builder(
            Counter.class,
            NamespacedKey.parse("test:typed"),
            1,
            ID,
            Counter::id,
            v -> new Counter(v.get(ID), v.get(N))
        )
            .field(N, Counter::number)
            .build();
        try (var runtime = StorageRuntime.virtual(
            "sqlite-test",
            me.blueslime.meteor.core.concurrency.TaskLimits.of(4, 16)
        )) {
            var repo = runtime.open(
                codec,
                SqliteStorage.connect(
                    "jdbc:sqlite:" + dir.resolve("typed.db"),
                    null,
                    null,
                    codec.schema(),
                    limits,
                    2,
                    Duration.ofSeconds(5)
                )
            );
            assertTrue(
                repo.insertAsync(new Counter("async", 4))
                    .await(Duration.ofSeconds(5))
                    .orThrow()
                    .applied()
            );
            var r = repo.mutateAsync("async", StorageMutation.builder().increment(N, 6).build())
                .await(Duration.ofSeconds(5))
                .orThrow();
            assertEquals(10, r.current().orElseThrow().value().number());
        }
    }

    @Test
    void mismatchDoesNotEraseData() {
        try (var store = open()) {
            store.insert(row("keep", 7));
        }
        var incompatible = new StorageSchema(schema.collection(), 2, ID, List.of(N));
        assertThrows(
            StorageException.class,
            () -> SqliteStorage.connect(
                "jdbc:sqlite:" + dir.resolve("store.db"),
                null,
                null,
                incompatible,
                limits,
                1,
                Duration.ofSeconds(5)
            )
        );
        try (var store = open()) {
            assertEquals(7, N.read(store.find(StorageId.of("keep")).orElseThrow().data()));
        }
    }
}
