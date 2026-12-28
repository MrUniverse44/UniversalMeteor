package me.blueslime.meteor.minecraft.status.runtime;

import me.blueslime.meteor.minecraft.status.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Last-known-good publication. A failed preparation never replaces the visible value. */
public final class StatusPublication<T> implements PreparedStatus.Source<T>, AutoCloseable {
    private final PreparedStatus.Compiler<T> compiler;
    private final AtomicReference<PreparedStatus<T>> current = new AtomicReference<>();
    private boolean closed;
    private long requested;

    public StatusPublication(PreparedStatus.Compiler<T> compiler) {
        this.compiler = Objects.requireNonNull(compiler);
    }

    @Override
    public Optional<PreparedStatus<T>> current() {
        return Optional.ofNullable(current.get());
    }

    public boolean publish(StatusSnapshot snapshot) throws Exception {
        long ticket;
        synchronized (this) {
            if (closed) {
                throw new IllegalStateException("Publication closed");
            }
            ticket = ++requested;
        }
        var next = new PreparedStatus<>(snapshot, compiler.prepare(snapshot));
        synchronized (this) {
            if (closed || ticket != requested) {
                return false;
            }
            current.set(next);
            return true;
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        current.set(null);
    }
}
