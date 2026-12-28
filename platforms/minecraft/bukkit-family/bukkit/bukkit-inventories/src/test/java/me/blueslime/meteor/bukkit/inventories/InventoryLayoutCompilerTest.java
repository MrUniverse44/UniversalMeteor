package me.blueslime.meteor.bukkit.inventories;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.minecraft.items.api.ItemDefinition;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.text.api.Text;
import java.util.*;

class InventoryLayoutCompilerTest {
    ItemDefinition item(String s) {
        return new ItemDefinition(
            NamespacedKey.parse("test:" + s),
            "STONE",
            1,
            c -> Text.plain(s),
            List.of(),
            false,
            Optional.empty(),
            Optional.empty()
        );
    }

    @Test
    void reserveExplicitAndRespectForeignItems() {
        var flexible = item("first");
        var fixed = item("fixed");
        var helmet = item("helmet");
        var result = InventoryLayoutCompiler.compile(
            List.of(
                new InventoryLayoutCompiler.Entry(
                    flexible,
                    new InventoryLayoutCompiler.FirstEmpty(List.of(0, 1, 2))
                ),
                new InventoryLayoutCompiler.Entry(
                    fixed,
                    new InventoryLayoutCompiler.Hotbar(0)
                ),
                new InventoryLayoutCompiler.Entry(
                    helmet,
                    InventoryLayoutCompiler.Armor.HELMET
                )
            ),
            Set.of(1),
            false
        );
        assertEquals(fixed, result.slots().get(0));
        assertEquals(flexible, result.slots().get(2));
        assertEquals(helmet, result.slots().get(39));
        assertTrue(result.skipped().isEmpty());
    }

    @Test
    void noOverwriteWithoutOptIn() {
        var entry = new InventoryLayoutCompiler.Entry(
            item("blocked"),
            new InventoryLayoutCompiler.Exact(3)
        );
        assertEquals(
            List.of(entry.item().id()),
            InventoryLayoutCompiler.compile(List.of(entry), Set.of(3), false).skipped()
        );
        assertTrue(
            InventoryLayoutCompiler.compile(List.of(entry), Set.of(3), true)
                .slots()
                .containsKey(3)
        );
    }
}
