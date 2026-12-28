package me.blueslime.meteor.minecraft.network.runtime;

import me.blueslime.meteor.minecraft.network.api.BackendDirectory;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.core.events.*;
import java.util.*;

/**
 * Native backend membership and cache, not distributed presence. Stale probe completions cannot
 * resurrect a server.
 */
public final class LocalNetwork implements BackendDirectory.Mutable, AutoCloseable {
    public record Changed(
        long revision,
        ServerId id,
        Optional<Entry> entry
    ) implements Event {}

    private final EventBus events;
    private final int capacity;
    private volatile Snapshot snapshot = new Snapshot(0, Map.of());
    private boolean closed;

    public LocalNetwork(EventBus events, int capacity) {
        this.events = Objects.requireNonNull(events);
        if (capacity < 1) {
            throw new IllegalArgumentException("Capacity");
        }
        this.capacity = capacity;
    }

    public Snapshot snapshot() {
        return snapshot;
    }

    private void check() {
        if (closed) {
            throw new IllegalStateException("Network directory closed");
        }
    }

    private Changed set(ServerId id, Entry e) {
        var map = new HashMap<>(snapshot.backends());
        if (e == null) {
            map.remove(id);
        } else {
            map.put(id, e);
        }
        snapshot = new Snapshot(Math.incrementExact(snapshot.revision()), map);
        return new Changed(snapshot.revision(), id, Optional.ofNullable(e));
    }

    private void emit(Changed event) {
        if (!events.isClosed()) {
            events.publish(event);
        }
    }

    public void register(Backend backend) {
        Changed event;
        synchronized (this) {
            check();
            var current = snapshot.backends().get(backend.id());
            if (current != null && current.backend().equals(backend)) {
                return;
            }
            if (current == null && snapshot.backends().size() >= capacity) {
                throw new IllegalStateException("Backend capacity");
            }
            if (current != null && current.backend().incarnation().equals(backend.incarnation())) {
                throw new IllegalArgumentException("Changed server requires a new incarnation");
            }
            event = set(backend.id(), new Entry(backend, Observation.unknown(), 0));
        }
        emit(event);
    }

    public boolean unregister(ServerId id, UUID incarnation) {
        Changed event;
        synchronized (this) {
            check();
            var e = snapshot.backends().get(id);
            if (e == null || !e.backend().incarnation().equals(incarnation)) {
                return false;
            }
            event = set(id, null);
        }
        emit(event);
        return true;
    }

    public Optional<ProbeTicket> beginProbe(ServerId id) {
        synchronized (this) {
            check();
            var e = snapshot.backends().get(id);
            if (e == null) {
                return Optional.empty();
            }
            long n = Math.incrementExact(e.probeSequence());
            set(id, new Entry(e.backend(), e.observation(), n));
            return Optional.of(new ProbeTicket(e.backend(), n));
        }
    }

    public boolean completeProbe(ProbeTicket ticket, Observation result) {
        Changed event;
        synchronized (this) {
            if (closed) {
                return false;
            }
            var e = snapshot.backends().get(ticket.backend().id());
            if (e == null
                || !e.backend().incarnation().equals(ticket.backend().incarnation())
                || e.probeSequence() != ticket.sequence()) {
                return false;
            }
            // Consume this ticket, including on duplicate delivery.
            event = set(
                e.backend().id(),
                new Entry(
                    e.backend(),
                    Objects.requireNonNull(result),
                    Math.incrementExact(e.probeSequence())
                )
            );
        }
        emit(event);
        return true;
    }

    public synchronized void close() {
        if (!closed) {
            closed = true;
            snapshot = new Snapshot(Math.incrementExact(snapshot.revision()), Map.of());
        }
    }
}
