package me.blueslime.meteor.bukkit.inventories;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ManagedLayoutTest {
    private static boolean owned(String item) {
        return item != null && item.startsWith("meteor:");
    }

    @Test
    void strictReplacementIsRejectedBeforeWritingAndDefaultSkipsForeign() {
        var current = Map.of(0, "diamond", 1, "meteor:old", 3, "emerald");
        var requested = Map.of(0, "meteor:menu", 1, "meteor:selector", 2, "meteor:settings");
        assertThrows(
            IllegalStateException.class,
            () -> ManagedLayout.plan(
                current,
                requested,
                Objects::isNull,
                ManagedLayoutTest::owned,
                true
            )
        );
        var plan = ManagedLayout.plan(
            current,
            requested,
            Objects::isNull,
            ManagedLayoutTest::owned,
            false
        );
        assertEquals(Set.of(1, 2), plan.installed());
        assertEquals(Set.of(0), plan.skipped());
        var port = new Memory(current);
        ManagedLayout.commit(plan, port);
        assertEquals("diamond", port.read(0));
        assertEquals("emerald", port.read(3));
        assertEquals("meteor:selector", port.read(1));
        assertEquals("meteor:settings", port.read(2));
    }

    @Test
    void cleanupNeverTouchesForeignItemsEvenWhenManagedStackMovedOrLost() {
        var port = new Memory(Map.of(0, "diamond", 17, "meteor:stale", 40, "meteor:offhand"));
        ManagedLayout.commit(
            ManagedLayout.plan(
                port.values,
                Map.of(),
                Objects::isNull,
                ManagedLayoutTest::owned,
                false
            ),
            port
        );
        assertEquals(Map.of(0, "diamond"), port.values);
    }

    @Test
    void failedMidTransactionRollsBackOurWrites() {
        var current = Map.of(0, "meteor:old", 3, "emerald");
        var port = new Memory(current);
        var plan = ManagedLayout.plan(
            current,
            Map.of(0, "meteor:new", 1, "meteor:two"),
            Objects::isNull,
            ManagedLayoutTest::owned,
            false
        );
        port.failAt = 1;
        assertThrows(IllegalStateException.class, () -> ManagedLayout.commit(plan, port));
        assertEquals(current, port.values);
    }

    @Test
    void rollbackDoesNotOverwriteForeignConcurrentChange() {
        var current = Map.of(0, "meteor:old");
        var port = new Memory(current);
        var plan = ManagedLayout.plan(
            current,
            Map.of(0, "meteor:new", 1, "meteor:two"),
            Objects::isNull,
            ManagedLayoutTest::owned,
            false
        );
        port.failAt = 1;
        port.injectForeign = true;
        assertThrows(IllegalStateException.class, () -> ManagedLayout.commit(plan, port));
        assertEquals("diamond", port.read(0));
    }

    private static final class Memory implements ManagedLayout.Slots<String> {
        final Map<Integer, String> values;
        int failAt = -1;
        boolean injectForeign;

        Memory(Map<Integer, String> current) {
            values = new HashMap<>(current);
        }

        public String read(int slot) {
            return values.get(slot);
        }

        public void write(int slot, String value) {
            if (slot == failAt) {
                if (injectForeign) {
                    values.put(0, "diamond");
                }
                throw new IllegalStateException("write failed");
            }
            if (value == null) {
                values.remove(slot);
            } else {
                values.put(slot, value);
            }
        }
    }
}
