package me.blueslime.meteor.bukkit.inventories;

import java.util.*;
import java.util.function.Predicate;

/**
 * Explicit in-inventory relocation policy, not an off-inventory escrow. Every original is copied
 * into a confirmed free player storage slot before replacing the source. Restoration is optional
 * and never overwrites a foreign destination. On partial rollback preserve the original rather than
 * discard it.
 */
final class InventoryRelocation {
    record Move<T>(
        int original,
        int storage,
        T stack
    ) {}

    private record Write<T>(
        ManagedLayout.Change<T> change,
        Integer originalCopySource,
        T protectedCopy
    ) {}

    record Plan<T>(
        List<Write<T>> writes,
        Set<Integer> installed,
        Set<Integer> skipped,
        List<Move<T>> relocated
    ) {
        Plan {
            writes = List.copyOf(writes);
            installed = Set.copyOf(installed);
            skipped = Set.copyOf(skipped);
            relocated = List.copyOf(relocated);
        }
    }

    static <T> Plan<T> plan(
        Map<Integer, T> current,
        Map<Integer, T> requested,
        List<Move<T>> previous,
        Predicate<T> vacant,
        Predicate<T> managed,
        PlayerInventories.ReplacementPolicy policy
    ) {
        var virtual = new HashMap<>(current);
        var writes = new ArrayList<Write<T>>();
        var relocated = new ArrayList<Move<T>>();
        // Restore a prior relocation only if both endpoints still contain the expected layout.
        for (var move : previous) {
            T origin = virtual.get(move.original()), stored = virtual.get(move.storage());
            if (!Objects.equals(stored, move.stack())
                || !free(origin, vacant) && !managed.test(origin)) {
                continue;
            }
            copyThenMove(virtual, writes, move.storage(), move.original(), move.stack(), null);
        }
        if (policy == PlayerInventories.ReplacementPolicy.RELOCATE) {
            for (int slot : requested.keySet().stream().sorted().toList()) {
                T original = virtual.get(slot);
                if (free(original, vacant) || managed.test(original)) {
                    continue;
                }
                int storage = -1;
                for (int dest = 35; dest >= 0; dest--) {
                    if (!requested.containsKey(dest) && free(virtual.get(dest), vacant)) {
                        storage = dest;
                        break;
                    }
                }
                if (storage < 0) {
                    throw new IllegalStateException(
                        "No free player storage slot for original at " + slot
                    );
                }
                copyThenMove(virtual, writes, slot, storage, original, requested.get(slot));
                relocated.add(new Move<>(slot, storage, original));
            }
        }
        var finalPlan = ManagedLayout.plan(
            virtual,
            requested,
            vacant,
            managed,
            policy != PlayerInventories.ReplacementPolicy.SKIP
        );
        for (var change : finalPlan.changes()) {
            writes.add(new Write<>(change, null, null));
        }
        return new Plan<>(writes, finalPlan.installed(), finalPlan.skipped(), relocated);
    }

    private static <T> boolean free(T value, Predicate<T> vacant) {
        return value == null || vacant.test(value);
    }

    private static <T> void copyThenMove(
        Map<Integer, T> virtual,
        List<Write<T>> writes,
        int source,
        int destination,
        T original,
        T replacement
    ) {
        if (source == destination) {
            throw new IllegalStateException("Relocation source equals destination");
        }
        var copied = new ManagedLayout.Change<>(destination, virtual.get(destination), original);
        writes.add(new Write<>(copied, source, original));
        virtual.put(destination, original);
        var removed = new ManagedLayout.Change<>(source, original, replacement);
        writes.add(new Write<>(removed, null, null));
        virtual.put(source, replacement);
    }

    static <T> void commit(Plan<T> plan, ManagedLayout.Slots<T> slots) {
        var attempted = new ArrayList<Write<T>>();
        try {
            for (var write : plan.writes()) {
                var c = write.change();
                if (!Objects.equals(c.before(), slots.read(c.slot()))) {
                    throw new IllegalStateException(
                        "Inventory changed before relocation at " + c.slot()
                    );
                }
                attempted.add(write);
                slots.write(c.slot(), c.after());
                if (!Objects.equals(c.after(), slots.read(c.slot()))) {
                    throw new IllegalStateException(
                        "Inventory write did not commit at " + c.slot()
                    );
                }
            }
        } catch (RuntimeException failure) {
            for (var write : attempted.reversed()) {
                try {
                    var c = write.change();
                    if (!Objects.equals(c.after(), slots.read(c.slot()))) {
                        continue;
                    }
                    if (write.originalCopySource() != null
                        && !Objects.equals(
                            write.protectedCopy(),
                            slots.read(write.originalCopySource())
                        )) {
                        failure.addSuppressed(
                            new IllegalStateException(
                                "Original preserved at slot "
                                    + c.slot()
                                    + "; source changed during rollback"
                            )
                        );
                        continue;
                    }
                    slots.write(c.slot(), c.before());
                } catch (RuntimeException rollback) {
                    failure.addSuppressed(rollback);
                }
            }
            throw failure;
        }
    }
}
