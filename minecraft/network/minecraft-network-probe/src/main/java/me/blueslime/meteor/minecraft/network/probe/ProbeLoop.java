package me.blueslime.meteor.minecraft.network.probe;

import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.minecraft.network.api.BackendDirectory;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.time.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;

/** Optional bounded round-robin probing. Backoff and jitter are per backend incarnation. */
public final class ProbeLoop implements AutoCloseable {
    public record Policy(
        Duration tick,
        Duration ttl,
        Duration retryBase,
        Duration retryMaximum,
        int batch
    ) {
        public Policy {
            for (var value : List.of(tick, ttl, retryBase, retryMaximum)) {
                if (value.isNegative()
                    || value.isZero()
                    || value.compareTo(Duration.ofDays(1)) > 0) {
                    throw new IllegalArgumentException("Invalid probe interval");
                }
            }
            if (retryBase.compareTo(retryMaximum) > 0 || batch < 1 || batch > 4096) {
                throw new IllegalArgumentException("Invalid probe policy");
            }
        }
    }

    public record Health(
        long admitted,
        long failed,
        long deferred,
        int tracking,
        TimerState timerState
    ) {}

    private record State(
        UUID incarnation,
        long deadline,
        int failures,
        boolean inFlight
    ) {}

    private final NetworkProbe probe;
    private final BackendDirectory directory;
    private final Policy policy;
    private final TimerScope scope;
    private final TimerHandle timer;
    private final Map<ServerId, State> states = new HashMap<>();
    private final LongAdder admitted = new LongAdder(),
        failed = new LongAdder(),
        deferred = new LongAdder();
    private NamespacedKey cursor;
    private boolean closed;

    public ProbeLoop(
        NetworkProbe probe,
        BackendDirectory directory,
        TimerScheduler timers,
        NamespacedKey owner,
        Policy policy
    ) {
        this.probe = Objects.requireNonNull(probe);
        this.directory = Objects.requireNonNull(directory);
        this.policy = Objects.requireNonNull(policy);
        scope = timers.openScope(owner);
        TimerHandle handle;
        try {
            handle = scope.repeat(Duration.ZERO, policy.tick(), RepeatMode.FIXED_DELAY, this::tick);
        } catch (RuntimeException ex) {
            scope.close();
            throw ex;
        }
        timer = handle;
    }

    private void tick() {
        var snapshot = directory.snapshot();
        List<BackendDirectory.Entry> entries = snapshot.backends().values().stream()
            .sorted(Comparator.comparing(e -> e.backend().id().value()))
            .toList();
        synchronized (this) {
            if (closed) {
                return;
            }
            states.entrySet()
                .removeIf(
                    e -> {
                        var current = snapshot.backends().get(e.getKey());
                        return current == null
                            || !current.backend()
                                .incarnation()
                                .equals(e.getValue().incarnation());
                    }
                );
        }
        int size = entries.size();
        if (size == 0) {
            return;
        }
        int start = 0;
        if (cursor != null) {
            while (start < size
                && entries.get(start).backend().id().value().compareTo(cursor) <= 0) {
                start++;
            }
            if (start == size) {
                start = 0;
            }
        }
        int capacity = Math.min(policy.batch(), probe.available());
        if (capacity == 0) {
            deferred.increment();
            return;
        }
        for (int offset = 0; offset < size && capacity > 0; offset++) {
            var entry = entries.get((start + offset) % size);
            var backend = entry.backend();
            var id = backend.id();
            cursor = id.value();
            long now = System.nanoTime();
            synchronized (this) {
                if (closed) {
                    return;
                }
                var state = states.get(id);
                if (state != null && (state.inFlight() || now - state.deadline() < 0)) {
                    continue;
                }
                if (state == null
                    && entry.observation().freshness(Instant.now(), policy.ttl()) == BackendDirectory.Freshness.FRESH) {
                    continue;
                }
                states.put(
                    id,
                    new State(
                        backend.incarnation(),
                        now,
                        state == null ? 0 : state.failures(),
                        true
                    )
                );
            }
            try {
                probe.refresh(id)
                    .whenComplete(
                        (applied, error) -> finish(
                            id,
                            backend.incarnation(),
                            Boolean.TRUE.equals(applied),
                            error
                        )
                    );
                admitted.increment();
                capacity--;
            } catch (RejectedExecutionException ex) {
                finish(id, backend.incarnation(), false, ex);
                deferred.increment();
                return;
            } catch (RuntimeException ex) {
                finish(id, backend.incarnation(), false, ex);
                capacity--;
            }
        }
    }

    private synchronized void finish(
        ServerId id,
        UUID incarnation,
        boolean applied,
        Throwable error
    ) {
        var state = states.get(id);
        if (closed || state == null || !state.incarnation().equals(incarnation)) {
            return;
        }
        var current = directory.find(id);
        if (current.isEmpty()
            || !current.orElseThrow().backend().incarnation().equals(incarnation)) {
            states.remove(id);
            return;
        }
        boolean ok = error == null
            && applied
            && current.orElseThrow().observation().health() == BackendDirectory.Health.REACHABLE;
        int errors = ok ? 0 : Math.min(30, state.failures() + 1);
        if (!ok) {
            failed.increment();
        }
        long wait = policy.ttl().toNanos();
        if (!ok) {
            long base = policy.retryBase().toNanos(), max = policy.retryMaximum().toNanos();
            for (int i = 1; i < errors && base < max; i++) {
                base = Math.min(max, base * 2);
            }
            // Positive jitter up to 20%, bounded by retryMaximum.
            wait = Math.min(
                max,
                base + ThreadLocalRandom.current().nextLong(Math.max(1, base / 5))
            );
        }
        states.put(id, new State(incarnation, System.nanoTime() + wait, errors, false));
    }

    public synchronized Health health() {
        return new Health(
            admitted.sum(),
            failed.sum(),
            deferred.sum(),
            states.size(),
            timer.snapshot().state()
        );
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            states.clear();
        }
        scope.close();
    }
}
