package me.blueslime.meteor.compat.v3.storage;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.TaskLimits;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.codec.ReflectiveStorageCodecs;
import me.blueslime.meteor.storage.interfaces.*;
import me.blueslime.meteor.storage.runtime.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyRepositoryTest {
    record OldModel(
        @StorageIdentifier String id,
        int points
    ) implements StorageObject {}

    @Test
    void borrowedTypedRepositorySupportsLegacyOperationNames() throws Exception {
        var codec = ReflectiveStorageCodecs.create(
            OldModel.class,
            String.class,
            NamespacedKey.parse("test:legacy"),
            1
        );
        try (var runtime = StorageRuntime.virtual("compat-test", TaskLimits.of(2, 8))) {
            var storage = runtime.open(codec, new MemoryDocumentStore(codec.schema()));
            var legacy = new LegacyRepository<>(storage);
            var insert = legacy.saveOrUpdateAsync(new OldModel("a", 12))
                .toCompletableFuture()
                .get(2, TimeUnit.SECONDS);
            assertTrue(insert.applied());
            assertEquals(new OldModel("a", 12), legacy.loadByIdSync("a").orElseThrow());
            assertEquals(1, legacy.countAsync().toCompletableFuture().get());
            assertEquals(1, legacy.matchSync(StorageQuery.all()).items().size());
            assertTrue(
                legacy.deleteByIdSync("a", insert.current().orElseThrow().revision())
                    .applied()
            );
            assertTrue(legacy.loadByIdAsync("a").toCompletableFuture().get().isEmpty());
        }
    }
}
