package me.blueslime.meteor.minecraft.players.runtime;

import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.core.events.*;
import java.util.*;

/**
 * Immutable copy-on-write presence. Changes carry revisions, so observers can ignore stale events.
 */
public final class LocalPlayers implements PlayerDirectory.Mutable, AutoCloseable {
    /**
     * One atomic batch publication. Consumers interested in all mutations subscribe to both event
     * types.
     */
    public record BatchChanged(
        long revision,
        List<Changed> changes
    ) implements Event {
        public BatchChanged {
            changes = List.copyOf(changes);
        }
    }

    public record Changed(
        long revision,
        Optional<PlayerSnapshot> before,
        Optional<PlayerSnapshot> after
    )
        implements Event {}

    private final EventBus events;
    private final int capacity;
    private volatile View view = new View(0, Map.of());
    private boolean closed;

    public LocalPlayers(EventBus events, int capacity) {
        this.events = Objects.requireNonNull(events);
        if (capacity < 1) {
            throw new IllegalArgumentException("Capacity");
        }
        this.capacity = capacity;
    }

    public View snapshot() {
        return view;
    }

    public void join(PlayerSnapshot player) {
        change(player.id(), null, player, true);
    }

    public boolean update(PlayerSnapshot player) {
        return change(player.id(), player.session(), player, false);
    }

    @Override
    public int updateBatch(Collection<PlayerSnapshot> players) {
        var unique = new LinkedHashMap<PlayerId, PlayerSnapshot>();
        for (var player : players) {
            if (unique.putIfAbsent(player.id(), player) != null) {
                throw new IllegalArgumentException("Duplicate batch player");
            }
        }
        BatchChanged event = null;
        int accepted = 0;
        synchronized (this) {
            if (closed) {
                throw new IllegalStateException("Players closed");
            }
            var previous = view;
            Map<PlayerId, PlayerSnapshot> next = null;
            var changes = new ArrayList<Changed>();
            long revision = previous.revision();
            for (var player : unique.values()) {
                var old = previous.players().get(player.id());
                if (old == null
                    || !old.session().equals(player.session())
                    || player.observedAt().isBefore(old.observedAt())) {
                    continue;
                }
                accepted++;
                if (old.equals(player)) {
                    continue;
                }
                if (next == null) {
                    next = new HashMap<>(previous.players());
                    revision = Math.incrementExact(revision);
                }
                next.put(player.id(), player);
                changes.add(new Changed(revision, Optional.of(old), Optional.of(player)));
            }
            if (next != null) {
                view = new View(revision, next);
                event = new BatchChanged(revision, changes);
            }
        }
        if (event != null && !events.isClosed()) {
            events.publish(event);
        }
        return accepted;
    }

    public boolean leave(PlayerId id, UUID session) {
        return change(id, Objects.requireNonNull(session), null, false);
    }

    private boolean change(PlayerId id, UUID session, PlayerSnapshot after, boolean join) {
        Changed event;
        synchronized (this) {
            if (closed) {
                throw new IllegalStateException("Players closed");
            }
            var old = view.players().get(id);
            if (!join && (old == null || !old.session().equals(session))) {
                return false;
            }
            if (after != null
                && old != null
                && old.session().equals(after.session())
                && after.observedAt().isBefore(old.observedAt())) {
                return false;
            }
            if (old == null && view.players().size() >= capacity) {
                throw new IllegalStateException("Player capacity exceeded");
            }
            if (Objects.equals(old, after)) {
                return true;
            }
            var map = new HashMap<>(view.players());
            if (after == null) {
                map.remove(id);
            } else {
                map.put(id, after);
            }
            view = new View(Math.incrementExact(view.revision()), map);
            event = new Changed(
                view.revision(),
                Optional.ofNullable(old),
                Optional.ofNullable(after)
            );
        }
        if (!events.isClosed()) {
            events.publish(event);
        }
        return true;
    }

    public synchronized void close() {
        if (!closed) {
            closed = true;
            view = new View(Math.incrementExact(view.revision()), Map.of());
        }
    }
}
