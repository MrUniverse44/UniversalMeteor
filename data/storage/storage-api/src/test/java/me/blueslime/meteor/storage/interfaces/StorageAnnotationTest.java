package me.blueslime.meteor.storage.interfaces;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StorageAnnotationTest {
    record Player(
        @StorageIdentifier String name,
        @StorageKey(key = "current_server", defaultValue = "lobby") String server,
        @StorageExtraIdentifier String alias,
        @StorageIgnore String ephemeral
    )
        implements StorageObject {}

    @Test
    void recordComponentMetadataAndPropagation() throws Exception {
        var components = Player.class.getRecordComponents();
        assertNotNull(components[0].getAnnotation(StorageIdentifier.class));
        assertEquals("current_server", components[1].getAnnotation(StorageKey.class).key());
        assertEquals("lobby", components[1].getAnnotation(StorageKey.class).defaultValue());
        assertNotNull(components[2].getAnnotation(StorageExtraIdentifier.class));
        assertNotNull(components[3].getAnnotation(StorageIgnore.class));
        assertNotNull(Player.class.getDeclaredField("name").getAnnotation(StorageIdentifier.class));
        assertNotNull(
            Player.class
                .getDeclaredConstructor(
                    String.class,
                    String.class,
                    String.class,
                    String.class
                )
                .getParameters()[1]
                .getAnnotation(StorageKey.class)
        );
    }
}
