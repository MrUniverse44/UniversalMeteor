package me.blueslime.meteor.hytale.core;

import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import me.blueslime.meteor.platforms.api.scheduler.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;

/** Immediate world-owner dispatch. A bounded queue wait fails closed, not an alternate lane. */
public final class HytaleDispatch implements SchedulerDispatch {
    interface Lane {
        Object identity();

        boolean alive();

        boolean onThread();

        void execute(Runnable action);
    }

    private record NativeLane(
        World world
    ) implements Lane {
        public Object identity() {
            return world;
        }

        public boolean alive() {
            return world.isAlive();
        }

        public boolean onThread() {
            return world.isInThread();
        }

        public void execute(Runnable action) {
            world.execute(action);
        }
    }

    private final Function<UUID, Lane> lookup;
    private final ScheduledThreadPoolExecutor deadlines;
    private final long timeoutNanos;

    public HytaleDispatch(Supplier<Universe> universe, Duration maximumQueueWait) {
        this(
            id -> {
                var current = universe.get();
                if (current == null) {
                    return null;
                }
                var world = current.getWorld(id);
                return world == null ? null : new NativeLane(world);
            },
            maximumQueueWait
        );
        Objects.requireNonNull(universe);
    }

    HytaleDispatch(Function<UUID, Lane> lookup, Duration maximumQueueWait) {
        this.lookup = Objects.requireNonNull(lookup);
        if (Objects.requireNonNull(maximumQueueWait).isZero()
            || maximumQueueWait.isNegative()
            || maximumQueueWait.compareTo(Duration.ofMinutes(1)) > 0) {
            throw new IllegalArgumentException("Queue wait must be positive and at most 1 minute");
        }
        timeoutNanos = maximumQueueWait.toNanos();
        deadlines = new ScheduledThreadPoolExecutor(
            1,
            Thread.ofPlatform().daemon().name("meteor-hytale-queue-timeout").factory()
        );
        deadlines.setRemoveOnCancelPolicy(true);
        deadlines.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    private static Optional<UUID> worldId(ExecutionTarget target) {
        if (!(target instanceof ExecutionTarget.Region(var key, var x, var z))
            || !key.namespace().equals("hytale")) {
            return Optional.empty();
        }
        try {
            var id = UUID.fromString(key.path());
            return id.toString().equals(key.path()) ? Optional.of(id) : Optional.empty();
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    @Override
    public boolean supports(ExecutionTarget target, ScheduleDelay delay) {
        return worldId(target).isPresent() && delay.isZero();
    }

    @Override
    public boolean isOn(ExecutionTarget target) {
        var lane = worldId(target).map(lookup).orElse(null);
        return lane != null && lane.alive() && lane.onThread();
    }

    @Override
    public Ticket dispatch(
        ExecutionTarget target,
        ScheduleDelay delay,
        Runnable run,
        Consumer<Throwable> reject
    ) {
        if (!supports(target, delay)) {
            throw new UnsupportedOperationException(
                "Hytale supports immediate world-affine execution only"
            );
        }
        var id = worldId(target).orElseThrow();
        var lane = lookup.apply(id);
        if (lane == null || !lane.alive()) {
            throw new RejectedExecutionException("World unavailable: " + id);
        }
        var pending = new Pending(new Payload(run, reject));
        pending.timeout = deadlines.schedule(
            () -> pending.reject(new TimeoutException("World queue deadline: " + id)),
            timeoutNanos,
            TimeUnit.NANOSECONDS
        );
        try {
            lane.execute(
                () -> {
                    var payload = pending.claim();
                    if (payload == null) {
                        return;
                    }
                    Lane current;
                    try {
                        current = lookup.apply(id);
                        if (current == null
                            || current.identity() != lane.identity()
                            || !lane.alive()
                            || !lane.onThread()) {
                            payload.reject()
                                .accept(
                                    new RejectedExecutionException(
                                        "World generation/affinity changed: "
                                            + id
                                    )
                                );
                            return;
                        }
                    } catch (RuntimeException ex) {
                        payload.reject().accept(ex);
                        return;
                    }
                    payload.run().run();
                }
            );
        } catch (RuntimeException | Error ex) {
            pending.cancel();
            throw ex;
        }
        return pending::cancel;
    }

    @Override
    public void close() {
        deadlines.shutdownNow();
    }

    private record Payload(
        Runnable run,
        Consumer<Throwable> reject
    ) {}

    private static final class Pending {
        private final AtomicReference<Payload> payload;
        private volatile Future<?> timeout;

        Pending(Payload payload) {
            this.payload = new AtomicReference<>(payload);
        }

        Payload claim() {
            var value = payload.getAndSet(null);
            var timer = timeout;
            if (timer != null) {
                timer.cancel(false);
            }
            return value;
        }

        void reject(Throwable failure) {
            var value = claim();
            if (value != null) {
                value.reject().accept(failure);
            }
        }

        void cancel() {
            claim();
        }
    }
}
