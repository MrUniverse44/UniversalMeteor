package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.codec.*;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static me.blueslime.meteor.storage.api.StorageResult.Status.*;

class StorageRuntimeTest {
    static final StorageField<String> ID = StorageField.id(Codecs.STRING);
    static final StorageField<Integer> BALANCE = StorageField.required("balance", Codecs.INT);
    static final StorageField<String> NOTE = StorageField.nullable("note", Codecs.STRING);
    static final StorageField<List<String>> TAGS = StorageField.required("tags", Codecs.list(Codecs.STRING));
    static final StorageSchema SCHEMA = new StorageSchema(
        NamespacedKey.parse("test:accounts"),
        1,
        ID,
        List.of(BALANCE, NOTE, TAGS)
    );

    static DataValue.ObjectValue doc(String id, int balance) {
        return DataValue.object(
            Map.of(
                "_id",
                DataValue.string(id),
                "balance",
                DataValue.number(balance),
                "tags",
                DataValue.array(List.of())
            )
        );
    }

    static StorageId id(String value) {
        return StorageId.of(value);
    }

    @Test
    void revisionConflictsAndNoABAAfterDeleteReinsert() {
        try (var store = new MemoryDocumentStore(SCHEMA)) {
            var first = store.insert(doc("x", 1)).current().orElseThrow();
            assertEquals(CONFLICT, store.insert(doc("x", 2)).status());
            assertEquals(CONFLICT, store.replace(doc("x", 2), OptionalLong.of(999)).status());
            assertEquals(
                NO_CHANGE,
                store.replace(doc("x", 1), OptionalLong.of(first.revision())).status()
            );
            assertEquals(
                APPLIED,
                store.delete(id("x"), OptionalLong.of(first.revision())).status()
            );
            var newer = store.insert(doc("x", 3)).current().orElseThrow();
            assertTrue(newer.revision() > first.revision());
            assertEquals(
                CONFLICT,
                store.mutate(
                    id("x"),
                    StorageMutation.builder()
                        .expectRevision(first.revision())
                        .increment(BALANCE, 1)
                        .build()
                )
                    .status()
            );
            assertEquals(NOT_FOUND, store.delete(id("absent"), OptionalLong.empty()).status());
        }
    }

    @Test
    void queryDistinguishesMissingAndNullAndSortsStable() {
        try (var store = new MemoryDocumentStore(SCHEMA)) {
            store.insert(doc("b", 5).with("note", DataValue.nil()));
            store.insert(doc("a", 5));
            store.insert(doc("c", 8).with("note", DataValue.string("v")));
            assertEquals(
                List.of(id("a")),
                store
                    .query(StorageQuery.where(StoragePredicate.exists(NOTE, false)))
                    .items()
                    .stream()
                    .map(StorageDocument::id)
                    .toList()
            );
            assertEquals(
                List.of(id("b")),
                store.query(StorageQuery.where(StoragePredicate.isNull(NOTE))).items().stream()
                    .map(StorageDocument::id)
                    .toList()
            );
            var query = StorageQuery.where(
                StoragePredicate.and(
                    StoragePredicate.compare(
                        BALANCE,
                        StoragePredicate.Operator.GTE,
                        5
                    ),
                    StoragePredicate.in(ID, List.of("a", "b", "c"))
                )
            )
                .orderBy(BALANCE, StorageQuery.Direction.DESC)
                .page(2, 0);
            var page = store.query(query);
            assertEquals(
                List.of(id("c"), id("a")),
                page.items().stream().map(StorageDocument::id).toList()
            );
            assertEquals(2, page.nextOffset().orElseThrow());
            assertEquals(
                List.of(id("b")),
                store.query(query.page(2, 2)).items().stream()
                    .map(StorageDocument::id)
                    .toList()
            );
        }
    }

    @Test
    void conditionalMultiMutationAllOrNothing() {
        try (var store = new MemoryDocumentStore(SCHEMA)) {
            var first = store.insert(doc("x", 10)).current().orElseThrow();
            var rejected = StorageMutation.builder()
                .when(
                    StoragePredicate.compare(
                        BALANCE,
                        StoragePredicate.Operator.GT,
                        20
                    )
                )
                .increment(BALANCE, -1)
                .build();
            assertEquals(CONDITION_FAILED, store.mutate(id("x"), rejected).status());
            assertThrows(
                StorageException.class,
                () -> store.mutate(
                    id("x"),
                    StorageMutation.builder()
                        .set(NOTE, "changed")
                        .unset(BALANCE)
                        .build()
                )
            );
            assertEquals(first, store.find(id("x")).orElseThrow());
            assertThrows(
                StorageException.class,
                () -> store.mutate(
                    id("x"),
                    StorageMutation.builder()
                        .increment(BALANCE, Long.MAX_VALUE)
                        .build()
                )
            );
            var success = store.mutate(
                id("x"),
                StorageMutation.builder()
                    .expectRevision(first.revision())
                    .increment(BALANCE, -2)
                    .addUnique(TAGS, "member")
                    .addUnique(TAGS, "member")
                    .build()
            )
                .current()
                .orElseThrow();
            assertEquals(DataValue.number(8), success.data().get("balance").orElseThrow());
            assertEquals(
                DataValue.array(List.of(DataValue.string("member"))),
                success.data().get("tags").orElseThrow()
            );
            assertEquals(1, store.count(StoragePredicate.contains(TAGS, "member")));
            assertEquals(
                APPLIED,
                store.mutate(
                    id("x"),
                    StorageMutation.builder().removeValue(TAGS, "member").build()
                )
                    .status()
            );
        }
    }

    @Test
    void failedPersistenceCannotPublishInMemoryCandidate() {
        var fail = new AtomicBoolean();
        try (var store = new TransactionalDocumentStore(SCHEMA, StorageLimits.defaults(), List.of()) {
            protected void persist(
                Map<StorageId, StorageDocument> candidate,
                long revision
            ) {
                if (fail.get()) {
                    throw new StorageException(StorageException.Code.IO, "disk error");
                }
            }
        }) {
            var original = store.insert(doc("x", 1)).current().orElseThrow();
            fail.set(true);
            assertThrows(
                StorageException.class,
                () -> store.mutate(
                    id("x"),
                    StorageMutation.builder().increment(BALANCE, 1).build()
                )
            );
            assertEquals(original, store.find(id("x")).orElseThrow());
        }
    }

    @Test
    void concurrentMutationDoesNotLoseUpdates() throws Exception {
        try (var store = new MemoryDocumentStore(SCHEMA);
            var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            store.insert(doc("x", 0));
            var tasks = new ArrayList<Future<?>>();
            for (int i = 0; i < 200; i++) {
                tasks.add(
                    executor.submit(
                        () -> assertEquals(
                            APPLIED,
                            store.mutate(
                                id("x"),
                                StorageMutation.builder()
                                    .increment(BALANCE, 1)
                                    .build()
                            )
                                .status()
                        )
                    )
                );
            }
            for (var t : tasks) {
                t.get(5, TimeUnit.SECONDS);
            }
            assertEquals(
                DataValue.number(200),
                store.find(id("x")).orElseThrow().data().get("balance").orElseThrow()
            );
        }
    }

    static final class User {
        String id;
        int balance;

        User(String id, int balance) {
            this.id = id;
            this.balance = balance;
        }
    }

    static StorageCodec<User, String> codec() {
        return StorageCodecs.builder(
            User.class,
            NamespacedKey.parse("test:typed"),
            1,
            ID,
            u -> u.id,
            v -> new User(v.get(ID), v.get(BALANCE))
        )
            .field(BALANCE, u -> u.balance)
            .build();
    }

    @Test
    void asyncWriteSnapshotsMutableEntityAndUsesVirtualThread() throws Exception {
        var codec = codec();
        var store = new MemoryDocumentStore(codec.schema());
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var io = TaskExecutor.io("test", TaskLimits.of(1, 8));
            var runtime = new StorageRuntime(io, Duration.ofSeconds(2))) {
            var blocker = io.submit(
                c -> {
                    entered.countDown();
                    release.await();
                    return null;
                }
            );
            var repo = runtime.open(codec, store);
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            var entity = new User("one", 7);
            var pending = repo.insertAsync(entity);
            entity.balance = 99;
            release.countDown();
            blocker.await(Duration.ofSeconds(3));
            var inserted = pending.await(Duration.ofSeconds(3)).orThrow();
            assertEquals(7, inserted.current().orElseThrow().value().balance);
            assertEquals(7, repo.find("one").orElseThrow().value().balance);
            repo.close();
            assertThrows(StorageException.class, () -> repo.find("one"));
            var other = io.submit(c -> Thread.currentThread().isVirtual());
            assertTrue(other.await(Duration.ofSeconds(3)).orThrow());
        } finally {
            release.countDown();
        }
    }

    @Test
    void closeBlockedWhileGateCallbackActiveAndRetry() {
        var codec = codec();
        var store = new MemoryDocumentStore(codec.schema());
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var runtime = StorageRuntime.virtual("storage", new TaskLimits(2, 8, Duration.ofMillis(50)));
        var gate = new StorageWorkGate() {
            public <V> V invoke(Callable<V> work) throws Exception {
                entered.countDown();
                release.await();
                return work.call();
            }
        };
        var repo = runtime.open(codec, store, gate);
        var thread = Thread.ofPlatform().start(() -> repo.insert(new User("x", 1)));
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertThrows(StorageException.class, repo::close);
            assertTrue(store.find(id("x")).isEmpty());
            assertThrows(StorageException.class, () -> repo.find("x"));
        } catch (InterruptedException ex) {
            throw new AssertionError(ex);
        } finally {
            release.countDown();
            try {
                thread.join(3000);
            } catch (InterruptedException ex) {
                throw new AssertionError(ex);
            }
            runtime.close();
        }
        assertThrows(StorageException.class, () -> store.find(id("x")));
    }

    @Test
    void runtimeRejectsDoubleOwnershipOfBackend() {
        var codec = codec();
        var store = new MemoryDocumentStore(codec.schema());
        try (var runtime = StorageRuntime.virtual("storage", TaskLimits.of(2, 8))) {
            var repo = runtime.open(codec, store);
            assertThrows(IllegalArgumentException.class, () -> runtime.open(codec, store));
            repo.close();
        }
    }

    @Test
    void upsertAndCountUseAtomicStoreAndTypedPredicates() {
        try (var store = new MemoryDocumentStore(SCHEMA)) {
            var created = store.upsert(doc("x", 3));
            assertEquals(APPLIED, created.status());
            assertTrue(created.previous().isEmpty());
            var updated = store.upsert(doc("x", 9));
            assertEquals(APPLIED, updated.status());
            assertTrue(
                updated.current().orElseThrow().revision() > created.current().orElseThrow().revision()
            );
            assertEquals(NO_CHANGE, store.upsert(doc("x", 9)).status());
            store.insert(doc("y", 1));
            assertEquals(1, store.count(BALANCE.gte(5)));
            assertEquals(2, store.count(NOTE.missing()));
        }
    }
}
