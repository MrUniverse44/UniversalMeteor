package me.blueslime.meteor.compat.v3.storage;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.storage.codec.ReflectiveStorageCodecs;
import me.blueslime.meteor.storage.codec.StorageCodec;
import me.blueslime.meteor.storage.interfaces.StorageObject;

import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.codec.*;
import me.blueslime.meteor.storage.interfaces.*;
import me.blueslime.meteor.storage.runtime.MemoryDocumentStore;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LegacyDataMigrationTest {
    record Account(
        @StorageIdentifier String id,
        @StorageExtraIdentifier String alias,
        int balance,
        boolean active
    )
        implements StorageObject {}

    private final StorageCodec<Account, String> codec = ReflectiveStorageCodecs.<Account, String>create(
        Account.class,
        String.class,
        NamespacedKey.of("test", "account"),
        1
    );

    private final LegacyDataMigration.Limits limits = LegacyDataMigration.Limits.defaults();

    private LegacyDataMigration.Mapping aliases() {
        return new LegacyDataMigration.Mapping(Map.of(), Map.of(), Set.of(), true);
    }

    private List<LegacyDataMigration.Input> fixtures() throws Exception {
        return LegacyDataMigration.readYamlDirectory(
            Path.of(
                Objects.requireNonNull(getClass().getResource("/baseline/yaml/Account"))
                    .toURI()
            ),
            limits
        );
    }

    @Test
    void v3YamlPlanInsertReadIdentityAndRollbackOnlyUnchanged() throws Exception {
        var source = fixtures();
        assertEquals(2, source.size());
        assertThrows(
            StorageException.class,
            () -> LegacyDataMigration.plan(
                source,
                codec.schema(),
                LegacyDataMigration.Mapping.strict(),
                limits
            )
        );
        var plan = LegacyDataMigration.plan(source, codec.schema(), aliases(), limits);
        assertEquals(2, plan.entries().size());
        assertTrue(
            plan.entries().stream()
                .allMatch(
                    e -> e.removed().equals(List.of("_extras"))
                        && e.sourceSha256().length() == 64
                )
        );
        try (var store = new MemoryDocumentStore(codec.schema())) {
            assertEquals(0, store.count(StoragePredicate.all()));
            var receipt = LegacyDataMigration.insert(plan, store);
            assertTrue(receipt.complete());
            var account = codec.decode(store.find(StorageId.of("account-1")).orElseThrow().data());
            assertEquals(new Account("account-1", "alice", 125, true), account);
            assertFalse(LegacyDataMigration.insert(plan, store).complete());
            assertEquals(2, store.count(StoragePredicate.all()));
            store.upsert(codec.encode(new Account("account-2", "bob", 100, false)));
            var rollback = LegacyDataMigration.rollback(receipt, store);
            assertEquals(List.of(StorageId.of("account-1")), rollback.removed());
            assertEquals(List.of(StorageId.of("account-2")), rollback.retained());
            assertEquals(
                100,
                codec.decode(store.find(StorageId.of("account-2")).orElseThrow().data())
                    .balance()
            );
        }
    }

    @Test
    void strictSourceAndExplicitTypeMapping() throws Exception {
        byte[] row = "{\"alias\":\"c\",\"balance\":\"55\",\"active\":true}"
            .getBytes(StandardCharsets.UTF_8);
        var input = LegacyDataMigration.readSqlRow("account-3", row, limits);
        assertThrows(
            StorageException.class,
            () -> LegacyDataMigration.plan(
                List.of(input),
                codec.schema(),
                LegacyDataMigration.Mapping.strict(),
                limits
            )
        );
        var mapping = new LegacyDataMigration.Mapping(
            Map.of(),
            Map.of(
                "balance",
                value -> DataValue.number(
                    Long.parseLong(Codecs.STRING.decode(value))
                )
            ),
            Set.of(),
            false
        );
        assertEquals(
            new Account("account-3", "c", 55, true),
            codec.decode(
                LegacyDataMigration.plan(List.of(input), codec.schema(), mapping, limits)
                    .entries()
                    .getFirst()
                    .data()
            )
        );
        assertThrows(
            java.io.IOException.class,
            () -> LegacyDataMigration.readSqlRow(
                "x",
                "{\"_id\":\"y\"}".getBytes(StandardCharsets.UTF_8),
                limits
            )
        );
    }

    @Test
    void rejectAliasLossDuplicateIdentifierAndCollision() throws Exception {
        var source = fixtures();
        assertThrows(
            IllegalArgumentException.class,
            () -> LegacyDataMigration.plan(
                List.of(source.getFirst(), source.getFirst()),
                codec.schema(),
                aliases(),
                limits
            )
        );

        var old = source.getFirst();
        var mismatch = new LegacyDataMigration.Input(
            old.source(),
            old.sha256(),
            old.data()
                .with(
                    "_extras",
                    DataValue.array(List.of(DataValue.string("wrong")))
                )
        );

        assertThrows(
            IllegalArgumentException.class,
            () -> LegacyDataMigration.plan(
                List.of(mismatch),
                codec.schema(),
                aliases(),
                limits
            )
        );

        var collision = LegacyDataMigration.plan(source, codec.schema(), aliases(), limits);

        try (var store = new MemoryDocumentStore(codec.schema())) {
            store.insert(codec.encode(new Account("account-2", "prior", 1, false)));
            var result = LegacyDataMigration.insert(collision, store);
            assertFalse(result.complete());
            assertTrue(result.inserted().isEmpty());
            assertTrue(store.find(StorageId.of("account-1")).isEmpty());
        }
    }

    @Test
    void rejectSymbolicLink(@TempDir Path dir) throws Exception {
        Path original = dir.resolve("original.txt");
        Files.writeString(original, "_id: test");
        Path link = dir.resolve("link.yml");

        try {
            Files.createSymbolicLink(link, original.getFileName());
        } catch (java.io.IOException
            | UnsupportedOperationException
            | SecurityException unavailable) {
            org.junit.jupiter.api.Assumptions.assumeTrue(
                false,
                () -> "Symbolic links unavailable: " + unavailable.getMessage()
            );
        }

        assertTrue(Files.isSymbolicLink(link));
        assertThrows(
            java.io.IOException.class,
            () -> LegacyDataMigration.readYamlDirectory(dir, limits)
        );
    }
}
