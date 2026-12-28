package me.blueslime.meteor.storage.migration;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.MemoryDocumentStore;
import me.blueslime.meteor.serialization.api.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.io.*;
import java.nio.file.*;
import java.lang.reflect.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class MigrationPlanTest {
    private static final MigrationLimits LIMITS = MigrationLimits.DEFAULT;
    private static final StorageField<String> ALIAS = StorageField.required("alias", Codecs.STRING).secondary();
    private static final StorageField<Long> SEQUENCE = StorageField.required("sequence", Codecs.LONG);
    private static final StorageSchema SCHEMA = new StorageSchema(
        NamespacedKey.parse("test:legacy"),
        1,
        StorageField.id(Codecs.STRING),
        List.of(
            ALIAS,
            SEQUENCE,
            StorageField.required("binary", Codecs.STRING),
            StorageField.required("counts", Codecs.map(Codecs.INT)),
            StorageField.required("tags", Codecs.list(Codecs.STRING))
        )
    );

    private static LegacySnapshot actualFixture(String filename) throws IOException {
        try (var stream = MigrationPlanTest.class.getResourceAsStream("/" + filename)) {
            return JsonLinesSource.read(
                stream,
                filename,
                Map.of("player-one", "account-1"),
                LIMITS
            );
        }
    }

    @Test
    void realV3MapperOutputPreservesLongBinaryAndAliases() throws Exception {
        var mapping = new MigrationPlan.Mapping(
            Map.of(),
            Map.of("binary", LegacyValues::binaryBase64),
            Map.of(),
            false
        );
        var relaxed = actualFixture("v3-account-relaxed.json");
        var extended = actualFixture("v3-account-extended.json");
        assertThrows(
            IllegalArgumentException.class,
            () -> MigrationPlan.build(
                extended,
                SCHEMA,
                MigrationPlan.Mapping.strict(),
                LIMITS
            )
        );
        var left = MigrationPlan.build(relaxed, SCHEMA, mapping, LIMITS);
        var right = MigrationPlan.build(extended, SCHEMA, mapping, LIMITS);
        assertEquals(left.entries().getFirst().data(), right.entries().getFirst().data());
        assertEquals(9007199254740993L, SEQUENCE.read(right.entries().getFirst().data()));
        assertEquals(
            DataValue.string("AAEC/w=="),
            right.entries().getFirst().data().get("binary").orElseThrow()
        );
        assertNotEquals(left.fingerprint(), right.fingerprint());
        try (var store = new MemoryDocumentStore(SCHEMA)) {
            var execution = new MigrationExecution(right, store);
            execution.preflight();
            assertEquals(0, store.count(StoragePredicate.all()));
            var receipt = execution.apply();
            assertTrue(receipt.complete());
            assertEquals(1, receipt.inserted().size());
            assertEquals(
                right.entries().getFirst().data(),
                store.find(StorageId.of("account-1")).orElseThrow().data()
            );
            assertEquals(List.of(StorageId.of("account-1")), execution.rollback().removed());
            assertEquals(0, store.count(StoragePredicate.all()));
        }
    }

    @Test
    void existingTargetRejectedAndChangedRowsNeverRolledBack() throws Exception {
        var plan = MigrationPlan.build(
            actualFixture("v3-account-extended.json"),
            SCHEMA,
            new MigrationPlan.Mapping(
                Map.of(),
                Map.of("binary", LegacyValues::binaryBase64),
                Map.of(),
                false
            ),
            LIMITS
        );
        try (var store = new MemoryDocumentStore(SCHEMA)) {
            var execution = new MigrationExecution(plan, store);
            assertTrue(execution.apply().complete());
            assertFalse(new MigrationExecution(plan, store).apply().complete());
            store.mutate(
                StorageId.of("account-1"),
                StorageMutation.builder().increment(SEQUENCE, 1).build()
            );
            assertEquals(List.of(StorageId.of("account-1")), execution.rollback().retained());
            assertEquals(
                9007199254740994L,
                SEQUENCE.read(store.find(StorageId.of("account-1")).orElseThrow().data())
            );
            assertThrows(IllegalStateException.class, execution::apply);
        }
    }

    @Test
    void journalCapturesUncertainCommitWithoutDeletingUnknownRow(@TempDir Path directory)
        throws Exception {
        var plan = MigrationPlan.build(
            actualFixture("v3-account-extended.json"),
            SCHEMA,
            new MigrationPlan.Mapping(
                Map.of(),
                Map.of("binary", LegacyValues::binaryBase64),
                Map.of(),
                false
            ),
            LIMITS
        );
        try (var real = new MemoryDocumentStore(SCHEMA)) {
            var unstable = (DocumentStore) Proxy.newProxyInstance(
                DocumentStore.class.getClassLoader(),
                new Class<?>[] { DocumentStore.class },
                (proxy, method, args) -> {
                    try {
                        Object result = method.invoke(real, args);
                        if (method.getName().equals("insert")) {
                            throw new IllegalStateException(
                                "Network lost after commit"
                            );
                        }
                        return result;
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                }
            );
            Path path = directory.resolve("journal.jsonl");
            try (var journal = MigrationJournal.create(path, plan, "disposable-target")) {
                var execution = new MigrationExecution(plan, unstable);
                var receipt = execution.apply(journal);
                assertFalse(receipt.complete());
                assertTrue(receipt.inserted().isEmpty());
                assertEquals(StorageId.of("account-1"), receipt.uncertainId().orElseThrow());
                assertEquals(List.of(StorageId.of("account-1")), execution.rollback().retained());
                assertTrue(real.find(StorageId.of("account-1")).isPresent());
            }
            var lines = Files.readAllLines(path);
            assertEquals(2, lines.size());
            assertTrue(lines.get(0).contains("\"event\":\"header\""));
            assertTrue(lines.get(1).contains("\"event\":\"intent\""));
            assertFalse(lines.get(1).contains("AAEC/w=="));
            assertThrows(
                FileAlreadyExistsException.class,
                () -> MigrationJournal.create(path, plan, "other")
            );
        }
    }

    @Test
    void badAliasDuplicateIdentityAndOutputExpansionFailBeforeWrites() throws Exception {
        var bytes = LegacyValues.utf8("{\"_id\":\"a\",\"alias\":\"Name\"}");
        var schema = new StorageSchema(
            NamespacedKey.parse("test:aliases"),
            1,
            StorageField.id(Codecs.STRING),
            List.of(ALIAS)
        );
        var b = LegacySnapshot.builder(LIMITS).addJson("a", "fixture", bytes, false);
        assertThrows(
            IllegalArgumentException.class,
            () -> b.addJson("a", "duplicate", bytes, false)
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> MigrationPlan.build(
                b.build(),
                schema,
                MigrationPlan.Mapping.strict(),
                LIMITS
            )
        );
        b.addAlias("name", "a");
        var limits = new MigrationLimits(10, 10, 200, 1024);
        assertThrows(
            IllegalArgumentException.class,
            () -> MigrationPlan.build(
                b.build(),
                schema,
                new MigrationPlan.Mapping(
                    Map.of(),
                    Map.of("alias", v -> DataValue.string("a".repeat(400))),
                    Map.of(),
                    true
                ),
                limits
            )
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> LegacySnapshot.builder(LIMITS).addAlias("ghost", "absent").build()
        );
    }
}
