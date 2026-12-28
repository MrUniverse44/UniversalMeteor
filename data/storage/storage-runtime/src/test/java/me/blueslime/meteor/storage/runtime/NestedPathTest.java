package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class NestedPathTest {
    @Test
    void nestedLiteralPathsCompareMutateAndFailAtomically() {
        var model = StorageField.required("profile", Codecs.OBJECT);
        var schema = new StorageSchema(
            NamespacedKey.parse("test:nested"),
            1,
            StorageField.id(Codecs.STRING),
            List.of(model)
        );
        try (var store = new MemoryDocumentStore(schema)) {
            var p = StoragePath.of("profile", "stats", "win.count");
            var alias = StoragePath.of("profile", "names", "alias");
            var doc = DataValue.object(
                Map.of(
                    "_id",
                    DataValue.string("a"),
                    "profile",
                    DataValue.object(
                        Map.of(
                            "stats",
                            DataValue.object(
                                Map.of(
                                    "win.count",
                                    DataValue.number(7)
                                )
                            )
                        )
                    )
                )
            );
            store.insert(doc);
            assertEquals(
                1,
                store.count(p.compare(StoragePredicate.Operator.GT, DataValue.number(6)))
            );
            assertEquals(1, store.count(alias.exists(false)));
            var r = store.mutate(
                StorageId.of("a"),
                StorageMutation.builder()
                    .when(p.eq(DataValue.number(7)))
                    .increment(p, new BigDecimal("0.123"))
                    .set(alias, DataValue.string("Ñick"))
                    .build()
            );
            assertTrue(r.applied());
            assertEquals(1, store.count(p.eq(DataValue.number(new BigDecimal("7.123")))));
            assertEquals(
                1,
                store.count(
                    alias.text(
                        StoragePredicate.TextMatch.STARTS_WITH,
                        "ñ",
                        StoragePredicate.Case.INSENSITIVE
                    )
                )
            );
            assertThrows(
                StorageException.class,
                () -> store.mutate(
                    StorageId.of("a"),
                    StorageMutation.builder()
                        .increment(p, 1)
                        .increment(alias, 2)
                        .build()
                )
            );
            assertEquals(1, store.count(p.eq(DataValue.number(new BigDecimal("7.123")))));
            assertTrue(
                store.mutate(StorageId.of("a"), StorageMutation.builder().unset(alias).build())
                    .applied()
            );
            assertEquals(1, store.count(alias.exists(false)));
            assertThrows(
                IllegalArgumentException.class,
                () -> StorageMutation.builder()
                    .set(StoragePath.of("_id", "child"), DataValue.string("bad"))
            );
        }
    }
}
