package me.blueslime.meteor.bukkit.inventories;

import java.util.*;
import java.util.function.Predicate;

/**
 * Computes a layout transaction without moving a single foreign stack. Native callers supply
 * detached copies and execute its writes on the owning lane. Occupied foreign slots may be skipped,
 * never overwritten: a durable escrow is required before offering replacement semantics.
 */
public final class ManagedLayout {
    private ManagedLayout() {}

    public record Change<T>(
        int slot,
        T before,
        T after
    ) {}

    public record Plan<T>(
        List<Change<T>> changes,
        Set<Integer> installed,
        Set<Integer> skipped
    ) {
        public Plan {
            changes = List.copyOf(changes);
            installed = Set.copyOf(installed);
            skipped = Set.copyOf(skipped);
        }
    }

    public static <T> Plan<T> plan(
        Map<Integer, T> current,
        Map<Integer, T> requested,
        Predicate<T> vacant,
        Predicate<T> managed,
        boolean replaceOccupied
    ) {
        Objects.requireNonNull(current);
        Objects.requireNonNull(requested);
        Objects.requireNonNull(vacant);
        Objects.requireNonNull(managed);
        if (requested.keySet().stream().anyMatch(slot -> slot == null || slot < 0 || slot > 40)) {
            throw new IllegalArgumentException("Invalid player inventory slot");
        }
        for (var value : requested.values()) {
            if (value == null || vacant.test(value) || !managed.test(value)) {
                throw new IllegalArgumentException(
                    "Requested stack must be a marked managed stack"
                );
            }
        }

        var installed = new LinkedHashSet<Integer>();
        var skipped = new LinkedHashSet<Integer>();
        var changes = new ArrayList<Change<T>>();
        for (int slot = 0; slot <= 40; slot++) {
            T before = current.get(slot);
            boolean free = before == null || vacant.test(before);
            boolean wasManaged = !free && managed.test(before);
            T desired = requested.get(slot);
            if (desired != null) {
                if (!free && !wasManaged) {
                    if (replaceOccupied) {
                        throw new IllegalStateException(
                            "Refusing to replace occupied slot "
                                + slot
                                + " without durable escrow"
                        );
                    }
                    skipped.add(slot);
                    continue;
                }
                installed.add(slot);
                if (!Objects.equals(before, desired)) {
                    changes.add(new Change<>(slot, before, desired));
                }
            } else if (wasManaged) {
                changes.add(new Change<>(slot, before, null));
            }
        }
        return new Plan<>(changes, installed, skipped);
    }

    public interface Slots<T> {
        T read(int slot);

        void write(int slot, T value);
    }

    /**
     * Preflight each owned write. If a write fails, undo only changes which still contain our exact
     * attempted value. Never overwrite a changed foreign slot.
     */
    public static <T> void commit(Plan<T> plan, Slots<T> slots) {
        var attempted = new ArrayList<Change<T>>();
        try {
            for (var change : plan.changes()) {
                if (!Objects.equals(change.before(), slots.read(change.slot()))) {
                    throw new IllegalStateException(
                        "Inventory changed before commit in slot " + change.slot()
                    );
                }
                attempted.add(change);
                slots.write(change.slot(), change.after());
                if (!Objects.equals(change.after(), slots.read(change.slot()))) {
                    throw new IllegalStateException(
                        "Inventory write did not commit in slot " + change.slot()
                    );
                }
            }
        } catch (RuntimeException failure) {
            for (var change : attempted.reversed()) {
                try {
                    if (Objects.equals(change.after(), slots.read(change.slot()))) {
                        slots.write(change.slot(), change.before());
                    }
                } catch (RuntimeException rollback) {
                    failure.addSuppressed(rollback);
                }
            }
            throw failure;
        }
    }
}
