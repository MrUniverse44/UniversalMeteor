package me.blueslime.meteor.bukkit.ui;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SessionRegistryTest {
    @Test
    void staleCloseCannotRemoveNewSession() {
        var registry = new SessionRegistry<String>();
        var player = UUID.randomUUID();
        var first = new SessionRegistry.Session<>(UUID.randomUUID(), "old");
        var second = new SessionRegistry.Session<>(UUID.randomUUID(), "new");
        assertTrue(registry.replace(player, first).isEmpty());
        assertEquals(first, registry.replace(player, second).orElseThrow());
        assertFalse(registry.remove(player, first));
        assertEquals(second, registry.current(player).orElseThrow());
        assertTrue(registry.remove(player, second));
        assertTrue(registry.current(player).isEmpty());
    }
}
