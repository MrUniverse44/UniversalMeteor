package me.blueslime.meteor.bukkit.commands;

import org.bukkit.command.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BukkitCommandMapAccessTest {
    static final class MapPort extends SimpleCommandMap {
        MapPort() {
            super(null);
        }

        Map<String, Command> labels() {
            return knownCommands;
        }
    }

    private Command command(String name, String... aliases) {
        return new Command(name, "", "", List.of(aliases)) {
            public boolean execute(CommandSender sender, String label, String[] args) {
                return true;
            }
        };
    }

    @Test
    void actualBukkitMapRejectsForeignAliasesAndRetiresOwnIdentityOnly() {
        var map = new MapPort();
        var count = new AtomicInteger();
        var access = new BukkitCommandMapAccess(map, map.labels(), count::incrementAndGet);
        var foreign = command("foreign", "blocked");
        assertTrue(map.register("other", foreign));
        assertFalse(
            access.register("meteor", command("new", "blocked"), List.of("new", "blocked"))
        );
        assertNull(map.getCommand("new"));
        assertSame(foreign, map.getCommand("blocked"));
        var own = command("meteor-test", "mt");
        assertTrue(access.register("meteor", own, List.of("meteor-test", "mt")));
        assertSame(own, map.getCommand("mt"));
        assertSame(own, map.getCommand("meteor:meteor-test"));
        // If a foreign registrar later replaces an alias, retirement must not delete it.
        map.labels().put("mt", foreign);
        access.remove(own);
        assertNull(map.getCommand("meteor-test"));
        assertNull(map.getCommand("meteor:meteor-test"));
        assertSame(foreign, map.getCommand("mt"));
        assertSame(foreign, map.getCommand("other:foreign"));
        assertFalse(own.isRegistered());
        access.synchronize();
        assertEquals(1, count.get());
    }
}
