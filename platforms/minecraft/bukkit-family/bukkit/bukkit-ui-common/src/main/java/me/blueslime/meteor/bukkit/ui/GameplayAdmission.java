package me.blueslime.meteor.bukkit.ui;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Sealing prevents a new UI transaction from publishing after shutdown cleanup begins. */
public final class GameplayAdmission {
    private final CompletableFuture<Void> drained = new CompletableFuture<>();
    private int active;
    private boolean sealed;

    public Lease enter() {
        synchronized (this) {
            if (sealed) {
                throw new RejectedExecutionException("Gameplay admissions sealed");
            }
            active++;
            return new Lease();
        }
    }

    public CompletionStage<Void> seal() {
        boolean complete;
        synchronized (this) {
            sealed = true;
            complete = active == 0;
        }
        if (complete) {
            drained.complete(null);
        }
        return drained.minimalCompletionStage();
    }

    public synchronized boolean sealed() {
        return sealed;
    }

    public final class Lease implements AutoCloseable {
        private final AtomicBoolean exited = new AtomicBoolean();

        @Override
        public void close() {
            if (!exited.compareAndSet(false, true)) {
                return;
            }
            boolean complete;
            synchronized (GameplayAdmission.this) {
                active--;
                complete = sealed && active == 0;
            }
            if (complete) {
                drained.complete(null);
            }
        }
    }
}
