package me.blueslime.meteor.minecraft.items.api;

import me.blueslime.meteor.minecraft.items.api.ItemOptions;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.DataValue;
import me.blueslime.meteor.text.api.Text;
import java.util.*;

class ItemOptionsTest {
    @Test
    void detachedBookAndEnchants() {
        var key = NamespacedKey.parse("minecraft:sharpness");
        var tags = new HashMap<String, DataValue>();
        tags.put("owner", DataValue.string("lobby"));
        var options = ItemOptions.builder()
            .damage(5)
            .enchant(key, 3)
            .flag("HIDE_ENCHANTS")
            .book(
                new ItemOptions.Book(
                    Optional.of(c -> Text.plain("Title")),
                    Optional.empty(),
                    List.of(c -> Text.plain("Page"))
                )
            )
            .tag("owner", tags.get("owner"))
            .build();
        tags.clear();
        assertEquals(3, options.enchantments().get(key));
        assertEquals(1, options.book().orElseThrow().pages().size());
        assertThrows(UnsupportedOperationException.class, () -> options.persistentData().clear());
    }

    @Test
    void invalidMetadataRejectedBeforeRendering() {
        assertThrows(
            IllegalArgumentException.class,
            () -> ItemOptions.builder().damage(-1).build()
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> ItemOptions.builder().leatherColor(0x1234567).build()
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> ItemOptions.builder().tag("meteor_item", DataValue.string("spoof")).build()
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> ItemOptions.builder().chargedProjectiles(List.of("TNT")).build()
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> ItemOptions.builder().ominousLevel(5).build()
        );
    }
}
