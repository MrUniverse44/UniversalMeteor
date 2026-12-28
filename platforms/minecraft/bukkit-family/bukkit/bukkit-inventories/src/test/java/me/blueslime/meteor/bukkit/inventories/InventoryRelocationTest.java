package me.blueslime.meteor.bukkit.inventories;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InventoryRelocationTest {
    private static boolean managed(String stack) {
        return stack.startsWith("meteor:");
    }

    @Test
    void explicitRelocationRetainsOriginalAndRestoresOnClear() {
        var inv = new Memory(Map.of(0, "diamond", 1, "emerald", 40, "shield"));
        var original = Map.copyOf(inv.values);
        var plan = InventoryRelocation.plan(
            inv.values,
            Map.of(0, "meteor:menu", 40, "meteor:exit"),
            List.of(),
            Objects::isNull,
            InventoryRelocationTest::managed,
            PlayerInventories.ReplacementPolicy.RELOCATE
        );
        InventoryRelocation.commit(plan, inv);
        assertEquals("diamond", inv.read(35));
        assertEquals("shield", inv.read(34));
        assertEquals("meteor:menu", inv.read(0));
        var clear = InventoryRelocation.plan(
            inv.values,
            Map.of(),
            plan.relocated(),
            Objects::isNull,
            InventoryRelocationTest::managed,
            PlayerInventories.ReplacementPolicy.SKIP
        );
        InventoryRelocation.commit(clear, inv);
        assertEquals(original, inv.values);
    }

    @Test
    void noCapacityRejectsBeforeWritingAndChangedOriginalIsNotOverwritten() {
        var full = new HashMap<Integer, String>();
        for (int i = 0; i < 36; i++) {
            full.put(i, "foreign" + i);
        }
        assertThrows(
            IllegalStateException.class,
            () -> InventoryRelocation.plan(
                full,
                Map.of(0, "meteor:menu"),
                List.of(),
                Objects::isNull,
                InventoryRelocationTest::managed,
                PlayerInventories.ReplacementPolicy.RELOCATE
            )
        );
        assertEquals(36, full.size());
        var inv = new Memory(Map.of(0, "meteor:menu", 35, "diamond"));
        var moves = List.of(new InventoryRelocation.Move<>(0, 35, "diamond"));
        inv.values.put(0, "different");
        InventoryRelocation.commit(
            InventoryRelocation.plan(
                inv.values,
                Map.of(),
                moves,
                Objects::isNull,
                InventoryRelocationTest::managed,
                PlayerInventories.ReplacementPolicy.SKIP
            ),
            inv
        );
        assertEquals(Map.of(0, "different", 35, "diamond"), inv.values);
    }

    @Test
    void partialRollbackKeepsOriginalCopyIfSourceWasExternallyChanged() {
        var inv = new Memory(Map.of(0, "diamond"));
        var plan = InventoryRelocation.plan(
            inv.values,
            Map.of(0, "meteor:menu"),
            List.of(),
            Objects::isNull,
            InventoryRelocationTest::managed,
            PlayerInventories.ReplacementPolicy.RELOCATE
        );
        inv.failAt = 0;
        inv.foreignOnFail = true;
        var failure = assertThrows(
            IllegalStateException.class,
            () -> InventoryRelocation.commit(plan, inv)
        );
        assertEquals("diamond", inv.read(35));
        assertEquals("foreign", inv.read(0));
        assertTrue(failure.getSuppressed().length > 0);
    }

    @Test
    void failedReplacementRollsBackCopyWhenOriginalStillAtSource() {
        var inv = new Memory(Map.of(0, "diamond"));
        var plan = InventoryRelocation.plan(
            inv.values,
            Map.of(0, "meteor:menu"),
            List.of(),
            Objects::isNull,
            InventoryRelocationTest::managed,
            PlayerInventories.ReplacementPolicy.RELOCATE
        );
        inv.failAt = 0;
        assertThrows(IllegalStateException.class, () -> InventoryRelocation.commit(plan, inv));
        assertEquals(Map.of(0, "diamond"), inv.values);
    }

    private static final class Memory implements ManagedLayout.Slots<String> {
        final Map<Integer, String> values;
        int failAt = -1;
        boolean foreignOnFail;

        Memory(Map<Integer, String> values) {
            this.values = new HashMap<>(values);
        }

        public String read(int slot) {
            return values.get(slot);
        }

        public void write(int slot, String stack) {
            if (slot == failAt) {
                if (foreignOnFail) {
                    values.put(slot, "foreign");
                }
                throw new IllegalStateException("Native write failed");
            }
            if (stack == null) {
                values.remove(slot);
            } else {
                values.put(slot, stack);
            }
        }
    }
}
