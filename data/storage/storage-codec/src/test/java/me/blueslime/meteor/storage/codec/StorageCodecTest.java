package me.blueslime.meteor.storage.codec;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.interfaces.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class StorageCodecTest {
    record User(
        String id,
        int balance,
        Optional<String> note
    ) {}

    @Test
    void typedManualCodecRoundTripAndDefaults() {
        var id = StorageField.id(Codecs.STRING);
        var balance = StorageField.optional("balance", Codecs.INT, DataValue.number(0));
        var note = StorageField.optional("note", Codecs.optional(Codecs.STRING), DataValue.nil());
        var codec = StorageCodecs.builder(
            User.class,
            NamespacedKey.parse("test:user"),
            1,
            id,
            User::id,
            v -> new User(v.get(id), v.get(balance), v.get(note))
        )
            .field(balance, User::balance)
            .field(note, User::note)
            .build();
        var original = new User("x", 12, Optional.of("hello"));
        assertEquals(original, codec.decode(codec.encode(original)));
        assertEquals(
            new User("x", 0, Optional.empty()),
            codec.decode(DataValue.object(Map.of("_id", DataValue.string("x"))))
        );
        assertThrows(
            StorageException.class,
            () -> codec.decode(codec.encode(original).with("balance", DataValue.string("12")))
        );
    }

    record Legacy(
        @StorageIdentifier UUID id,
        @StorageKey(key = "points") int balance,
        @StorageExtraIdentifier String alias,
        @StorageIgnore String ignored
    )
        implements StorageObject {}

    static class Mutable implements StorageObject {
        @StorageIdentifier
        private final String id;

        @StorageKey(key = "points")
        private int value;

        @StorageIgnore
        private String ignored = "local";

        @StorageConstructor
        Mutable(@StorageIdentifier String id) {
            this.id = id;
        }
    }

    @Test
    void explicitLegacyRecordWithIgnoredAndSecondary() {
        var codec = ReflectiveStorageCodecs.create(
            Legacy.class,
            UUID.class,
            NamespacedKey.parse("test:legacy"),
            1
        );
        var value = new Legacy(UUID.randomUUID(), 3, "player", "not saved");
        var encoded = codec.encode(value);
        assertTrue(encoded.get("ignored").isEmpty());
        assertEquals(DataValue.number(3), encoded.get("points").orElseThrow());
        assertTrue(codec.schema().field("alias").secondaryIdentifier());
        assertEquals(new Legacy(value.id, 3, "player", null), codec.decode(encoded));
    }

    @Test
    void legacyConstructorAndMutablePrivateField() {
        var codec = ReflectiveStorageCodecs.create(
            Mutable.class,
            String.class,
            NamespacedKey.parse("test:mutable"),
            1
        );
        var value = new Mutable("x");
        value.value = 7;
        value.ignored = "changed";
        var decoded = codec.decode(codec.encode(value));
        assertEquals("x", decoded.id);
        assertEquals(7, decoded.value);
        assertEquals("local", decoded.ignored);
    }

    @Test
    void codecTypesRejectOverflowsAndDuplicateSetValues() {
        assertThrows(
            ArithmeticException.class,
            () -> StorageCodecs.BYTE.decode(DataValue.number(128))
        );
        assertThrows(SerializationException.class, () -> StorageCodecs.DOUBLE.encode(Double.NaN));
        assertThrows(
            SerializationException.class,
            () -> StorageCodecs.set(Codecs.STRING)
                .decode(
                    DataValue.array(
                        List.of(
                            DataValue.string("x"),
                            DataValue.string("x")
                        )
                    )
                )
        );
    }
}
