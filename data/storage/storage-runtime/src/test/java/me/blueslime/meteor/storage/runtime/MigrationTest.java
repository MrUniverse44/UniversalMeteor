package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class MigrationTest {
    StorageSchema schema(String id) {
        return new StorageSchema(
            NamespacedKey.parse(id),
            1,
            StorageField.id(Codecs.STRING),
            List.of(StorageField.required("n", Codecs.INT))
        );
    }

    DataValue.ObjectValue row(String id, int n) {
        return DataValue.object(Map.of("_id", DataValue.string(id), "n", DataValue.number(n)));
    }

    @Test
    void dryRunAndIdempotentCopy() {
        try (var a = new MemoryDocumentStore(schema("test:a"));
            var b = new MemoryDocumentStore(schema("test:b"))) {
            a.insert(row("a", 1));
            a.insert(row("b", 2));
            var plan = StorageMigration.plan(a, b, java.util.function.UnaryOperator.identity(), 10, 1);
            assertEquals(0, b.count(StoragePredicate.all()));
            assertEquals(2, StorageMigration.copy(plan, b).inserted());
            assertEquals(2, StorageMigration.copy(plan, b).identical());
            assertEquals(2, a.count(StoragePredicate.all()));
        }
    }

    @Test
    void conflictNeverOverwrites() {
        try (var a = new MemoryDocumentStore(schema("test:a"));
            var b = new MemoryDocumentStore(schema("test:b"))) {
            a.insert(row("a", 1));
            b.insert(row("a", 9));
            var plan = StorageMigration.plan(a, b, java.util.function.UnaryOperator.identity(), 10, 2);
            assertEquals(List.of(StorageId.of("a")), plan.conflicts());
            assertEquals(0, StorageMigration.copy(plan, b).inserted());
            assertEquals(row("a", 9), b.find(StorageId.of("a")).orElseThrow().data());
        }
    }
}
