package me.blueslime.meteor.storage.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class StorageContractsTest {
    static final StorageField<String> ID = StorageField.id(Codecs.STRING);

    @Test
    void primaryAndLiteralSchemaKeysValidated() {
        var name = StorageField.required("display.name", Codecs.STRING);
        var schema = new StorageSchema(NamespacedKey.parse("demo:users"), 1, ID, List.of(name));
        var doc = DataValue.object(
            Map.of(
                "_id",
                DataValue.string("a"),
                "display.name",
                DataValue.string("Jane")
            )
        );
        assertEquals(StorageId.of("a"), schema.validate(doc));
        assertThrows(
            StorageException.class,
            () -> schema.validate(doc.with("unknown", DataValue.nil()))
        );
        assertThrows(
            StorageException.class,
            () -> schema.validate(DataValue.object(Map.of("_id", DataValue.string("a"))))
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> StorageField.required("_id", Codecs.STRING)
        );
        assertThrows(StorageException.class, () -> new StorageId(DataValue.bool(true)));
    }

    @Test
    void optionalMissingVersusExplicitNilAndDefault() {
        var comment = StorageField.nullable("comment", Codecs.STRING);
        var points = StorageField.optional("points", Codecs.INT, DataValue.number(7));
        var schema = new StorageSchema(NamespacedKey.parse("test:one"), 1, ID, List.of(comment, points));
        var doc = DataValue.object(Map.of("_id", DataValue.string("x")));
        schema.validate(doc);
        assertNull(comment.read(doc));
        assertEquals(7, points.read(doc));
        assertTrue(doc.get("comment").isEmpty());
        assertSame(
            DataValue.nil(),
            doc.with("comment", DataValue.nil()).get("comment").orElseThrow()
        );
        assertThrows(
            StorageException.class,
            () -> schema.validate(doc.with("points", DataValue.nil()))
        );
    }

    @Test
    void immutableQueryAndMutationProtectIdentity() {
        var count = StorageField.required("count", Codecs.INT);
        var base = StorageQuery.all();
        var changed = base.page(2, 3).orderBy(count, StorageQuery.Direction.DESC);
        assertEquals(100, base.limit());
        assertTrue(base.order().isEmpty());
        assertEquals(3, changed.offset());
        assertThrows(
            IllegalArgumentException.class,
            () -> StorageMutation.builder().set(ID, "new")
        );
        assertThrows(IllegalArgumentException.class, () -> StorageMutation.builder().build());
    }
}
