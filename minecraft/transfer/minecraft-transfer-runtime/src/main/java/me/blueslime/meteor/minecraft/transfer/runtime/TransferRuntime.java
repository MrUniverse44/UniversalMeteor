package me.blueslime.meteor.minecraft.transfer.runtime;

import me.blueslime.meteor.minecraft.transfer.api.*;
import me.blueslime.meteor.minecraft.model.PlayerId;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Per-player single flight, bounded admission, retirement only when native completion arrives. */
public final class TransferRuntime implements TransferService, AutoCloseable {
    private final TransferService adapter;
    private final int capacity;
    private final Duration timeout;
    private final Map<PlayerId, CompletableFuture<Result>> active = new HashMap<>();
    private boolean closed;

    public TransferRuntime(TransferService adapter, int capacity, Duration timeout) {
        this.adapter = Objects.requireNonNull(adapter);
        if (capacity < 1 || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("Invalid transfer limits");
        }
        this.capacity = capacity;
        this.timeout = timeout;
        timeout.toNanos();
    }

    public CompletionStage<Result> transfer(TransferRequest request) {
        Objects.requireNonNull(request);
        CompletableFuture<Result> f;
        synchronized (this) {
            if (closed || active.size() >= capacity || active.containsKey(request.player())) {
                return CompletableFuture.completedStage(Result.of(Status.BUSY));
            }
            f = new CompletableFuture<>();
            active.put(request.player(), f);
        }
        try {
            Objects.requireNonNull(adapter.transfer(request))
                .whenComplete(
                    (r, e) -> finish(
                        request.player(),
                        f,
                        e == null && r != null ? r : Result.of(Status.FAILED)
                    )
                );
        } catch (RuntimeException ex) {
            finish(request.player(), f, Result.of(Status.FAILED));
        } catch (Error ex) {
            finish(request.player(), f, Result.of(Status.FAILED));
            throw ex;
        }
        return f.minimalCompletionStage();
    }

    private void finish(PlayerId player, CompletableFuture<Result> f, Result result) {
        synchronized (this) {
            active.remove(player, f);
            notifyAll();
        }
        f.complete(result);
    }

    public synchronized int outstanding() {
        return active.size();
    }

    public synchronized void shutdown() {
        closed = true;
    }

    public synchronized void close() {
        closed = true;
        long start = System.nanoTime(), duration = timeout.toNanos();
        while (!active.isEmpty()) {
            long left = duration - (System.nanoTime() - start);
            if (left <= 0) {
                throw new IllegalStateException("Native transfers still outstanding");
            }
            try {
                TimeUnit.NANOSECONDS.timedWait(this, left);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted draining transfers", ex);
            }
        }
    }
}
