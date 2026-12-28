package me.blueslime.meteor.minecraft.network.probe;

import me.blueslime.meteor.minecraft.network.api.BackendDirectory;
import me.blueslime.meteor.minecraft.network.api.BackendDirectory.*;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.minecraft.status.client.StatusClient;
import me.blueslime.meteor.minecraft.status.client.StatusFailure;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Pull-based configured-server probes. Cache reads never query endpoints. Client ownership remains
 * with caller.
 */
public final class NetworkProbe implements AutoCloseable {
    private final StatusClient client;
    private final BackendDirectory.Mutable directory;
    private final int protocol, capacity;
    private final Map<ServerId, CompletableFuture<Boolean>> active = new HashMap<>();
    private boolean closed;

    public NetworkProbe(
        StatusClient client,
        BackendDirectory.Mutable directory,
        int protocol,
        int capacity
    ) {
        this.client = Objects.requireNonNull(client);
        this.directory = Objects.requireNonNull(directory);
        this.protocol = protocol;
        if (capacity < 1) {
            throw new IllegalArgumentException("Capacity");
        }
        this.capacity = capacity;
    }

    public CompletionStage<Boolean> refreshIfStale(ServerId id, Duration ttl) {
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("Positive probe TTL required");
        }
        var e = directory
            .find(id)
            .orElseThrow(() -> new IllegalArgumentException("Unknown server"));
        if (e.observation().freshness(Instant.now(), ttl) == Freshness.FRESH) {
            return CompletableFuture.completedStage(false);
        }
        return refresh(id);
    }

    public CompletionStage<Boolean> refresh(ServerId id) {
        CompletableFuture<Boolean> f;
        ProbeTicket ticket;
        synchronized (this) {
            if (closed) {
                throw new RejectedExecutionException("Probe closed");
            }
            var prior = active.get(id);
            if (prior != null) {
                return prior.minimalCompletionStage();
            }
            if (active.size() >= capacity) {
                throw new RejectedExecutionException("Probe capacity");
            }
            ticket = directory
                .beginProbe(id)
                .orElseThrow(() -> new IllegalArgumentException("Unknown server"));
            f = new CompletableFuture<>();
            active.put(id, f);
        }
        try {
            client.query(ticket.backend().endpoint(), protocol)
                .whenComplete(
                    (response, error) -> {
                        try {
                            boolean allowed;
                            synchronized (this) {
                                allowed = !closed;
                            }
                            Throwable cause = error;
                            while (cause instanceof CompletionException
                                && cause.getCause() != null) {
                                cause = cause.getCause();
                            }
                            if (cause != null && !(cause instanceof java.io.IOException)) {
                                finish(id, f, false, cause);
                                return;
                            }
                            boolean published = allowed
                                && directory.completeProbe(
                                    ticket,
                                    error == null
                                        ? new Observation(
                                            Health.REACHABLE,
                                            Instant.now(),
                                            Optional.of(
                                                response
                                                    .status()
                                            ),
                                            Optional.of(
                                                response
                                                    .elapsed()
                                            )
                                        )
                                        : new Observation(
                                            Health.UNREACHABLE,
                                            Instant.now(),
                                            Optional.empty(),
                                            Optional.empty(),
                                            Optional.of(
                                                cause instanceof StatusFailure failure
                                                    ? new Failure(
                                                        FailurePhase
                                                            .valueOf(
                                                                failure.phase()
                                                                    .name()
                                                            ),
                                                        failure
                                                            .timedOut()
                                                    )
                                                    : new Failure(
                                                        FailurePhase.UNSPECIFIED,
                                                        false
                                                    )
                                            )
                                        )
                                );
                            finish(id, f, published, null);
                        } catch (RuntimeException ex) {
                            finish(id, f, false, ex);
                        }
                    }
                );
        } catch (RuntimeException ex) {
            finish(id, f, false, ex);
        }
        return f.minimalCompletionStage();
    }

    private void finish(
        ServerId id,
        CompletableFuture<Boolean> f,
        boolean published,
        Throwable error
    ) {
        synchronized (this) {
            active.remove(id, f);
            notifyAll();
        }
        if (error != null) {
            f.completeExceptionally(error);
        } else {
            f.complete(published);
        }
    }

    public synchronized int outstanding() {
        return active.size();
    }

    public synchronized int available() {
        return closed ? 0 : Math.max(0, capacity - active.size());
    }

    /**
     * Seal. A previously claimed observation may finish. Close borrowed StatusClient, then
     * awaitIdle.
     */
    public synchronized void close() {
        closed = true;
    }

    public synchronized boolean awaitIdle(Duration timeout) throws InterruptedException {
        long ns = timeout.toNanos(), start = System.nanoTime();
        if (ns < 0) {
            throw new IllegalArgumentException("Negative timeout");
        }
        while (!active.isEmpty()) {
            long remaining = ns - (System.nanoTime() - start);
            if (remaining <= 0) {
                return false;
            }
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
        return true;
    }
}
