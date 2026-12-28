package me.blueslime.meteor.core.time;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.TaskBody;
import me.blueslime.meteor.core.concurrency.TaskScope;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** One activation's timer registrations and private underlying task scope. */
public final class TimerScope implements AutoCloseable {
    final TimerScheduler scheduler;
    final TaskScope workers;
    final Set<TimerScheduler.Registration> timers = new LinkedHashSet<>();
    boolean closed; // guarded by scheduler lock

    TimerScope(TimerScheduler scheduler, TaskScope workers) {
        this.scheduler = scheduler;
        this.workers = workers;
    }

    public NamespacedKey owner() {
        return workers.owner();
    }

    public boolean isClosed() {
        return scheduler.isClosed(this);
    }

    public int outstanding() {
        return scheduler.outstanding(this);
    }

    public TimerHandle schedule(Duration delay, TaskBody<?> task) {
        return scheduler.schedule(this, delay, null, null, task);
    }

    public TimerHandle schedule(Duration delay, Runnable task) {
        Objects.requireNonNull(task, "task");
        return schedule(
            delay,
            token -> {
                task.run();
                return null;
            }
        );
    }

    public TimerHandle repeat(
        Duration initialDelay,
        Duration interval,
        RepeatMode mode,
        TaskBody<?> task
    ) {
        return scheduler.schedule(
            this,
            initialDelay,
            Objects.requireNonNull(interval, "interval"),
            Objects.requireNonNull(mode, "mode"),
            task
        );
    }

    public TimerHandle repeat(
        Duration initialDelay,
        Duration interval,
        RepeatMode mode,
        Runnable task
    ) {
        Objects.requireNonNull(task, "task");
        return repeat(
            initialDelay,
            interval,
            mode,
            token -> {
                task.run();
                return null;
            }
        );
    }

    /** Seal admission, remove scheduled work, request cancellation of active iterations. */
    public void shutdown() {
        scheduler.shutdownScope(this);
    }

    /** Wait for a sealed scope's physical work retirement and schedule removal. */
    public boolean awaitTermination(Duration timeout) throws InterruptedException {
        return scheduler.awaitScope(this, Deadline.after(timeout));
    }

    /** Shutdown and join, subject to the cooperative shutdown budget. */
    @Override
    public void close() {
        scheduler.closeScope(this);
    }
}
