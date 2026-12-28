package me.blueslime.meteor.standalone.scheduler;

import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.scheduler.SchedulerShutdownException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** True single serial host lane, not a simulated Minecraft game thread. Wall time only. */
public final class StandaloneGlobalDispatch implements SchedulerDispatch {
    private final ScheduledThreadPoolExecutor executor;
    private final Duration shutdownTimeout;
    private volatile Thread global;

    public StandaloneGlobalDispatch(String name, Duration shutdownTimeout) {
        this.shutdownTimeout = Objects.requireNonNull(shutdownTimeout);
        if (shutdownTimeout.isNegative() || shutdownTimeout.isZero()) {
            throw new IllegalArgumentException("Invalid shutdown timeout");
        }
        shutdownTimeout.toNanos();
        executor = new ScheduledThreadPoolExecutor(
            1,
            r -> {
                var thread = Thread.ofPlatform()
                    .daemon()
                    .name(name + "-global")
                    .unstarted(r);
                global = thread;
                return thread;
            }
        );
        executor.setRemoveOnCancelPolicy(true);
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        executor.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
    }

    @Override
    public boolean supports(ExecutionTarget target, ScheduleDelay delay) {
        return target instanceof ExecutionTarget.Global && delay instanceof ScheduleDelay.WallTime;
    }

    @Override
    public boolean isOn(ExecutionTarget target) {
        return target instanceof ExecutionTarget.Global && Thread.currentThread() == global;
    }

    @Override
    public Ticket dispatch(
        ExecutionTarget target,
        ScheduleDelay delay,
        Runnable run,
        Consumer<Throwable> reject
    ) {
        if (!(target instanceof ExecutionTarget.Global)
            || !(delay instanceof ScheduleDelay.WallTime wall)) {
            throw new UnsupportedOperationException(
                "Standalone global lane supports wall time only"
            );
        }
        var future = executor.schedule(run, wall.value().toNanos(), TimeUnit.NANOSECONDS);
        return () -> future.cancel(false);
    }

    @Override
    public void close() {
        if (Thread.currentThread() == global) {
            throw new IllegalStateException("Do not join the standalone global lane from itself");
        }
        executor.shutdown();
        try {
            if (!executor.awaitTermination(shutdownTimeout.toNanos(), TimeUnit.NANOSECONDS)) {
                throw new SchedulerShutdownException("Standalone global lane still active");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new SchedulerShutdownException("Global lane shutdown interrupted", ex);
        }
    }
}
