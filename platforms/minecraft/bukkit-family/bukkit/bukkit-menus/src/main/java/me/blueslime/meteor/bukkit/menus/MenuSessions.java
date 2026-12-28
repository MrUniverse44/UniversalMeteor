package me.blueslime.meteor.bukkit.menus;

import java.util.*;

/**
 * Native-independent per-viewer open transaction. Native open can synchronously fire close events
 * for the previous view. Defer publication until the actual top inventory is known. Distinct
 * viewers may execute on independent lanes.
 */
final class MenuSessions<T> {
    record Attempt<T>(
        UUID viewer,
        T previous,
        T candidate
    ) {}

    record Transition<T>(
        T closed,
        T opened,
        boolean accepted
    ) {}

    private final Map<UUID, T> active = new HashMap<>();
    private final Map<UUID, Attempt<T>> pending = new HashMap<>();

    synchronized Optional<T> current(UUID viewer) {
        return Optional.ofNullable(active.get(viewer));
    }

    synchronized Optional<Attempt<T>> begin(UUID viewer, T candidate) {
        Objects.requireNonNull(viewer);
        Objects.requireNonNull(candidate);
        if (pending.containsKey(viewer)) {
            return Optional.empty();
        }
        var attempt = new Attempt<>(viewer, active.get(viewer), candidate);
        pending.put(viewer, attempt);
        return Optional.of(attempt);
    }

    synchronized Transition<T> finish(
        Attempt<T> attempt,
        boolean candidateVisible,
        boolean previousVisible
    ) {
        if (pending.get(attempt.viewer()) != attempt) {
            return new Transition<>(null, null, false);
        }
        pending.remove(attempt.viewer());
        if (candidateVisible) {
            active.put(attempt.viewer(), attempt.candidate());
            return new Transition<>(attempt.previous(), attempt.candidate(), true);
        }
        if (previousVisible && attempt.previous() != null) {
            active.put(attempt.viewer(), attempt.previous());
            return new Transition<>(null, null, false);
        }
        active.remove(attempt.viewer());
        return new Transition<>(attempt.previous(), null, false);
    }

    /** A close of the previous view during open is reconciled by finish, not lost prematurely. */
    synchronized Optional<T> nativeClosed(UUID viewer, T expected) {
        if (pending.containsKey(viewer) || active.get(viewer) != expected) {
            return Optional.empty();
        }
        active.remove(viewer);
        return Optional.of(expected);
    }

    synchronized Optional<T> retire(UUID viewer) {
        pending.remove(viewer);
        return Optional.ofNullable(active.remove(viewer));
    }

    synchronized boolean opening(UUID viewer) {
        return pending.containsKey(viewer);
    }

    synchronized Set<UUID> players() {
        var ids = new HashSet<>(active.keySet());
        ids.addAll(pending.keySet());
        return Set.copyOf(ids);
    }

    synchronized boolean isEmpty() {
        return active.isEmpty() && pending.isEmpty();
    }
}
