package me.blueslime.meteor.minecraft.status.refresh;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.time.TimerScope;
import me.blueslime.meteor.core.time.TimerHandle;
import me.blueslime.meteor.core.time.TimerState;
import me.blueslime.meteor.core.time.RepeatMode;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.container.api.RegistrationOptions;
import me.blueslime.meteor.container.api.ServiceKey;
import me.blueslime.meteor.minecraft.status.api.StatusPublisher;
import me.blueslime.meteor.minecraft.status.api.StatusRules;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.runtime.host.HostContext;
import me.blueslime.meteor.platforms.runtime.host.HostFeature;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.*;
import java.util.concurrent.CancellationException;

/**
 * Optional refresh pipeline: I/O/compilation on bounded host workers, publication on declared
 * native affinity, coalescing at most one in-flight generation. No work is done on ping itself.
 */
public final class StatusRefresh implements HostFeature.Session {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:status-refresh");

    @FunctionalInterface
    public interface Producer {
        /** Must read detached/cached data only. Native APIs belong to their affinity lane. */
        StatusRules produce() throws Exception;
    }

    @FunctionalInterface
    public interface ProducerFactory {
        /** Obtain dependencies once while the native host is starting. */
        Producer create(HostContext context) throws Exception;
    }

    public record Health(
        long publications,
        long failures,
        long coalesced,
        Optional<Instant> lastSuccess,
        boolean inFlight,
        Optional<TimerState> timerState
    ) {}

    private final HostContext context;
    private final Producer producer;
    private final StatusPublisher publisher;
    private final Duration interval;
    private final ExecutionTarget publishTarget;
    private final AtomicBoolean pending = new AtomicBoolean();
    private final AtomicLong publications = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private final AtomicLong consecutiveFailures = new AtomicLong();
    private final AtomicLong coalesced = new AtomicLong();
    private volatile Instant lastSuccess;
    private volatile boolean sealed;
    private TimerScope timer;
    private volatile TimerHandle timerHandle;
    private SchedulerScope nativeWork;
    private RegistrationHandle<StatusRefresh> registration;

    private StatusRefresh(
        HostContext context,
        Producer producer,
        Duration interval,
        ExecutionTarget publishTarget
    ) {
        this.context = Objects.requireNonNull(context);
        this.producer = Objects.requireNonNull(producer);
        this.publisher = context.services().require(StatusPublisher.class);
        this.interval = Objects.requireNonNull(interval);
        this.publishTarget = Objects.requireNonNull(publishTarget);
        if (interval.isZero() || interval.isNegative()) {
            throw new IllegalArgumentException("Positive interval required");
        }
        interval.toNanos();
        if (!context.scheduler().supports(publishTarget, ScheduleDelay.immediate())) {
            throw new IllegalArgumentException("Host does not support status publication affinity");
        }
    }

    public static HostFeature feature(
        ProducerFactory producer,
        Duration interval,
        ExecutionTarget publishTarget,
        NamespacedKey... dependencies
    ) {
        return HostFeature.of(
            ID,
            ctx -> new StatusRefresh(ctx, producer.create(ctx), interval, publishTarget),
            dependencies
        );
    }

    @Override
    public void start() {
        timer = context.timers().openScope(ID);
        nativeWork = context.scheduler().openScope(ID);
        registration = context.services()
            .register(
                ServiceKey.of(StatusRefresh.class),
                this,
                RegistrationOptions.ownedBy(this)
            );
        timerHandle = timer.repeat(Duration.ZERO, interval, RepeatMode.FIXED_DELAY, this::refresh);
    }

    private void refresh() {
        if (sealed) {
            return;
        }
        if (!pending.compareAndSet(false, true)) {
            coalesced.incrementAndGet();
            return;
        }
        boolean scheduled = false;
        try {
            StatusRules rules = Objects.requireNonNull(producer.produce());
            if (sealed) {
                return;
            }
            var task = nativeWork.submit(
                publishTarget,
                cancellation -> {
                    cancellation.checkpoint();
                    if (sealed) {
                        throw new CancellationException("Status refresh sealed");
                    }
                    if (!publisher.publish(rules)) {
                        throw new IllegalStateException(
                            "Status publication superseded"
                        );
                    }
                    return null;
                }
            );
            task.result()
                .whenComplete(
                    (result, error) -> {
                        try {
                            if (!sealed && error != null) {
                                failed(error);
                            } else if (error == null) {
                                lastSuccess = Instant.now();
                                publications.incrementAndGet();
                                consecutiveFailures.set(0);
                            }
                        } finally {
                            pending.set(false);
                        }
                    }
                );
            scheduled = true;
        } catch (Exception ex) {
            if (!sealed) {
                failed(ex);
            }
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        } finally {
            if (!scheduled) {
                pending.set(false);
            }
        }
    }

    private void failed(Throwable failure) {
        failures.incrementAndGet();
        long count = consecutiveFailures.incrementAndGet();
        // Log the first failure and exponentially spaced repeats, avoiding interval-rate log
        // floods.
        if ((count & (count - 1)) == 0) {
            context.logger()
                .warn("Status refresh failed; previous generation remains active", failure);
        }
    }

    public Health health() {
        return new Health(
            publications.get(),
            failures.get(),
            coalesced.get(),
            Optional.ofNullable(lastSuccess),
            pending.get(),
            Optional.ofNullable(timerHandle).map(h -> h.snapshot().state())
        );
    }

    @Override
    public void quiesce() throws InterruptedException {
        sealed = true;
        if (timer != null) {
            timer.shutdown();
        }
        if (nativeWork != null) {
            nativeWork.shutdown();
        }
        long started = System.nanoTime();
        long timeout = context.options().drainTimeout().toNanos();
        if (timer != null && !timer.awaitTermination(context.options().drainTimeout())) {
            throw new IllegalStateException("Status producers still active");
        }
        Duration remaining = Duration.ofNanos(Math.max(0, timeout - (System.nanoTime() - started)));
        if (nativeWork != null && !nativeWork.awaitIdle(remaining)) {
            throw new IllegalStateException("Status publications still active");
        }
    }

    @Override
    public void close() throws InterruptedException {
        quiesce();
        if (timer != null) {
            timer.close();
        }
        if (nativeWork != null) {
            nativeWork.close();
        }
        if (registration != null) {
            registration.close();
        }
    }
}
