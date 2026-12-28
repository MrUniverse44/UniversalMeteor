package me.blueslime.meteor.storage.yaml;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.StorageLimits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static me.blueslime.meteor.storage.api.StorageResult.Status.*;

class YamlDocumentStoreTest {
    @TempDir
    Path root;
    final StorageField<String> ID = StorageField.id(Codecs.STRING);
    final StorageField<Integer> AMOUNT = StorageField.required("amount", Codecs.INT);
    final StorageField<String> TEXT = StorageField.nullable("text", Codecs.STRING);
    final StorageSchema schema = new StorageSchema(NamespacedKey.parse("test:accounts"), 1, ID, List.of(AMOUNT, TEXT));

    DataValue.ObjectValue doc(String id, int amount) {
        return DataValue.object(
            Map.of("_id", DataValue.string(id), "amount", DataValue.number(amount))
        );
    }

    @Test
    void persistenceLockAndMonotonicRevisionAcrossRestart() throws Exception {
        long prior;
        try (var store = YamlDocumentStore.open(root, schema)) {
            var first = store.insert(doc("a", 1)).current().orElseThrow();
            prior = first.revision();
            assertThrows(StorageException.class, () -> YamlDocumentStore.open(root, schema));
            assertEquals(APPLIED, store.delete(StorageId.of("a"), OptionalLong.of(prior)).status());
        }
        try (var store = YamlDocumentStore.open(root, schema)) {
            var second = store.insert(doc("a", 3)).current().orElseThrow();
            assertTrue(second.revision() > prior);
            assertEquals(
                CONFLICT,
                store.mutate(
                    StorageId.of("a"),
                    StorageMutation.builder()
                        .expectRevision(prior)
                        .increment(AMOUNT, 1)
                        .build()
                )
                    .status()
            );
        }
        try (var store = YamlDocumentStore.open(root, schema)) {
            assertEquals(
                DataValue.number(3),
                store.find(StorageId.of("a")).orElseThrow().data().get("amount").orElseThrow()
            );
        }
    }

    @Test
    void malformedAndSchemaVersionMismatchNotOverwritten() throws Exception {
        Path file;
        try (var store = YamlDocumentStore.open(root, schema)) {
            file = store.file();
            store.insert(doc("x", 1));
        }
        String original = Files.readString(file);
        var other = new StorageSchema(schema.collection(), 2, ID, List.of(AMOUNT, TEXT));
        assertThrows(StorageException.class, () -> YamlDocumentStore.open(root, other));
        assertEquals(original, Files.readString(file));
        Files.writeString(file, "documents: [oops");
        assertThrows(StorageException.class, () -> YamlDocumentStore.open(root, schema));
        assertEquals("documents: [oops", Files.readString(file));
    }

    @Test
    void externalModificationPreservesExternalAndCommittedSnapshots() throws Exception {
        try (var store = YamlDocumentStore.open(root, schema)) {
            var initial = store.insert(doc("x", 1)).current().orElseThrow();
            Files.writeString(store.file(), "external: changed");
            assertThrows(
                StorageException.class,
                () -> store.mutate(
                    StorageId.of("x"),
                    StorageMutation.builder().increment(AMOUNT, 1).build()
                )
            );
            assertEquals(initial, store.find(StorageId.of("x")).orElseThrow());
            assertEquals("external: changed", Files.readString(store.file()));
        }
    }

    @Test
    void oversizedCandidateCannotPartiallyWrite() throws Exception {
        try (var store = YamlDocumentStore.open(
            root,
            schema,
            StorageLimits.defaults(),
            SerializationLimits.DEFAULT,
            600
        )) {
            var initial = store.insert(doc("x", 1)).current().orElseThrow();
            String old = Files.readString(store.file());
            assertThrows(
                StorageException.class,
                () -> store.mutate(
                    StorageId.of("x"),
                    StorageMutation.builder().set(TEXT, "x".repeat(3000)).build()
                )
            );
            assertEquals(initial, store.find(StorageId.of("x")).orElseThrow());
            assertEquals(old, Files.readString(store.file()));
        }
    }
}
