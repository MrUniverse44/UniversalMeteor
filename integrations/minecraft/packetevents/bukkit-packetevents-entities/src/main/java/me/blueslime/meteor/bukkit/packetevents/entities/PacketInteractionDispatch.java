package me.blueslime.meteor.bukkit.packetevents.entities;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.TaskExecutor;
import me.blueslime.meteor.core.concurrency.TaskScope;
import me.blueslime.meteor.minecraft.virtualentities.api.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.*;

/** Bounded asynchronous handoff. Plugin callbacks never execute on the packet receive thread. */
final class PacketInteractionDispatch implements VirtualInteractionSource, AutoCloseable {
    private record Registration(
        long id,
        Consumer<VirtualInteraction> listener
    ) {}

    private final TaskScope tasks;
    private final int maximum;
    private final Consumer<Throwable> errors;
    private volatile List<Registration> listeners = List.of();
    private long next;
    private int pending;
    private boolean closed;

    PacketInteractionDispatch(
        TaskExecutor executor,
        NamespacedKey owner,
        int maximum,
        Consumer<Throwable> errors
    ) {
        if (maximum < 1 || maximum > 4096) {
            throw new IllegalArgumentException("Invalid interaction queue capacity");
        }
        tasks = executor.openScope(owner);
        this.maximum = maximum;
        this.errors = Objects.requireNonNull(errors);
    }

    @Override
    public synchronized AutoCloseable subscribe(Consumer<VirtualInteraction> listener) {
        if (closed) {
            throw new IllegalStateException("Interaction dispatcher closed");
        }
        if (listeners.size() >= 64) {
            throw new RejectedExecutionException("Interaction listener limit");
        }
        var registration = new Registration(++next, Objects.requireNonNull(listener));
        var copy = new ArrayList<>(listeners);
        copy.add(registration);
        listeners = List.copyOf(copy);
        return () -> {
            synchronized (this) {
                var current = new ArrayList<>(listeners);
                current.remove(registration);
                listeners = List.copyOf(current);
            }
        };
    }

    void publish(VirtualInteraction event, BooleanSupplier stillLive) {
        synchronized (this) {
            if (closed || listeners.isEmpty() || pending >= maximum) {
                return;
            }
            pending++;
        }
        try {
            var job = tasks.submit(
                token -> {
                    token.checkpoint();
                    if (stillLive.getAsBoolean()) {
                        for (var registration : listeners) {
                            token.checkpoint();
                            if (!stillLive.getAsBoolean()) {
                                break;
                            }
                            if (!listeners.contains(registration)) {
                                continue;
                            }
                            try {
                                registration.listener().accept(event);
                            } catch (RuntimeException ex) {
                                errors.accept(ex);
                            }
                        }
                    }
                    return null;
                }
            );
            job.result()
                .whenComplete(
                    (r, e) -> {
                        synchronized (this) {
                            pending--;
                        }
                    }
                );
        } catch (RuntimeException ex) {
            synchronized (this) {
                pending--;
            }
            if (!(ex instanceof RejectedExecutionException)) {
                errors.accept(ex);
            }
        }
    }

    static boolean nearby(
        me.blueslime.meteor.minecraft.players.api.PlayerSnapshot player,
        VirtualEntity entity,
        Instant now
    ) {
        if (player.observedAt().isBefore(now.minusSeconds(2))) {
            return false;
        }
        return player.location()
            .filter(
                l -> {
                    var p = entity.location();
                    return l.world().equals(p.world())
                        && Math.hypot(
                            Math.hypot(l.x() - p.x(), l.z() - p.z()),
                            l.y() - p.y()
                        ) <= 8;
                }
            )
            .isPresent();
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            listeners = List.of();
        }
        tasks.close();
    }
}
