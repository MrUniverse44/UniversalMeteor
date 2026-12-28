package me.blueslime.meteor.core.time;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.TaskBody;
import me.blueslime.meteor.core.concurrency.TaskExecutor;
import me.blueslime.meteor.core.concurrency.TaskHandle;
import me.blueslime.meteor.core.concurrency.TaskResult;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Bounded, platform-neutral monotonic timers. The single control thread only dispatches iterations.
 * all user code runs on the borrowed TaskExecutor. No tick/native affinity. Each registration has
 * at most one pending timer or one in-flight iteration, never both. Saturation and iteration errors
 * fail the registration instead of silently retrying.
 */
public final class TimerScheduler implements AutoCloseable {
    private final String name;
    private final TaskExecutor executor;
    private final TimerLimits limits;
    private final ScheduledThreadPoolExecutor timer;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    private final Set<TimerScope> scopes = new LinkedHashSet<>();
    private boolean closed;
    private int outstanding;
    private long sequence;

    public TimerScheduler(String name, TaskExecutor executor, TimerLimits limits) {
        this.name = Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        this.executor = Objects.requireNonNull(executor, "executor");
        this.limits = Objects.requireNonNull(limits, "limits");
        var factory = Thread.ofPlatform()
            .daemon(true)
            .name(name + "-timer-", 0)
            .inheritInheritableThreadLocals(false)
            .factory();
        timer = new ScheduledThreadPoolExecutor(
            1,
            runnable -> {
                Thread thread = factory.newThread(runnable);
                // No extension TCCL on the shared control thread.
                thread.setContextClassLoader(TimerScheduler.class.getClassLoader());
                return thread;
            }
        );
        timer.setRemoveOnCancelPolicy(true);
        timer.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        timer.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
    }

    public TimerLimits limits() {
        return limits;
    }

    public TimerScope openScope(NamespacedKey owner) {
        Objects.requireNonNull(owner, "owner");
        lock.lock();
        try {
            if (closed) {
                throw new RejectedExecutionException(name + " is closed");
            }
            var scope = new TimerScope(this, executor.openScope(owner));
            scopes.add(scope);
            return scope;
        } finally {
            lock.unlock();
        }
    }

    public boolean isClosed() {
        lock.lock();
        try {
            return closed;
        } finally {
            lock.unlock();
        }
    }

    public boolean isTerminated() {
        lock.lock();
        try {
            return closed && outstanding == 0 && timer.isTerminated();
        } finally {
            lock.unlock();
        }
    }

    public int outstanding() {
        lock.lock();
        try {
            return outstanding;
        } finally {
            lock.unlock();
        }
    }

    /** Physical wait-queue size for diagnostics. Can change immediately after the read. */
    public int queuedControlTasks() {
        return timer.getQueue().size();
    }

    boolean isClosed(TimerScope scope) {
        lock.lock();
        try {
            return scope.closed;
        } finally {
            lock.unlock();
        }
    }

    int outstanding(TimerScope scope) {
        lock.lock();
        try {
            return scope.timers.size();
        } finally {
            lock.unlock();
        }
    }

    TimerHandle schedule(
        TimerScope scope,
        Duration delay,
        Duration interval,
        RepeatMode mode,
        TaskBody<?> body
    ) {
        long first = Deadline.nanos(delay);
        long period = interval == null ? 0 : Deadline.positiveNanos(interval);
        Objects.requireNonNull(body, "body");
        lock.lock();
        try {
            if (closed || scope.closed || scope.workers.isClosed()) {
                throw new RejectedExecutionException(name + " or timer scope is closed");
            }
            if (outstanding >= limits.maxScheduled()) {
                throw new RejectedExecutionException(name + " is saturated");
            }
            var registration = new Registration(this, scope, ++sequence, body, period, mode);
            scope.timers.add(registration);
            outstanding++;
            arm(registration, first, System.nanoTime() + first);
            return registration;
        } finally {
            lock.unlock();
        }
    }

    /** All methods below that mutate registrations are called under the control lock. */
    private void arm(Registration r, long delay, long due) {
        r.due = due;
        r.update(TimerState.WAITING, null);
        try {
            r.pending = timer.schedule(() -> dispatch(r), delay, TimeUnit.NANOSECONDS);
        } catch (RuntimeException | Error failure) {
            finish(r, TimerState.FAILED, failure);
        }
    }

    private void dispatch(Registration r) {
        lock.lock();
        try {
            if (r.scheduler != this || r.snapshot.state() != TimerState.WAITING) {
                return;
            }
            r.pending = null;
            // No user body is called under this lock. Capturing locally also avoids
            // reading a detached registration's body if cancellation wins the race.
            var body = r.body;
            TaskHandle<?> handle;
            try {
                handle = r.scope.workers.submit(body);
            } catch (RuntimeException | Error failure) {
                finish(r, TimerState.FAILED, failure);
                return;
            }
            r.running = handle;
            r.accepted++;
            r.update(TimerState.RUNNING, null);
            // The private stage has no user continuations. A very fast job can
            // already be complete here. The lock is deliberately reentrant.
            handle.result().whenComplete((result, failure) -> completed(r, result, failure));
        } finally {
            lock.unlock();
        }
    }

    private void completed(Registration r, TaskResult<?> result, Throwable stageFailure) {
        lock.lock();
        try {
            if (r.scheduler != this) {
                return;
            }
            r.running = null;
            Throwable failure = stageFailure;
            if (result instanceof TaskResult.Failure<?> failed) {
                failure = failed.cause();
            }
            if (result instanceof TaskResult.Cancelled<?> cancelled) {
                failure = cancelled.cause();
            }
            if (result instanceof TaskResult.Success<?>) {
                r.successful++;
            }
            if (r.snapshot.state() == TimerState.CANCELLING
                || closed
                || r.scope.closed
                || result instanceof TaskResult.Cancelled<?>) {
                finish(r, TimerState.CANCELLED, failure);
            } else if (failure != null) {
                finish(r, TimerState.FAILED, failure);
            } else if (r.period == 0) {
                finish(r, TimerState.COMPLETED, null);
            } else if (r.mode == RepeatMode.FIXED_DELAY) {
                arm(r, r.period, System.nanoTime() + r.period);
            } else {
                long now = System.nanoTime();
                long elapsed = now - r.due;
                // nanoTime differences are meaningful for intervals <= Long.MAX_VALUE ns.
                // A negative value can only be early dispatch or an out-of-range elapsed time.
                long missed = elapsed < 0 ? 0 : elapsed / r.period;
                long delay = elapsed < 0 ? r.period : r.period - elapsed % r.period;
                r.skipped = saturatingAdd(r.skipped, missed);
                arm(r, delay, now + delay);
            }
        } finally {
            lock.unlock();
        }
    }

    private static long saturatingAdd(long value, long add) {
        return Long.MAX_VALUE - value < add ? Long.MAX_VALUE : value + add;
    }

    private boolean cancel(Registration r) {
        lock.lock();
        try {
            return requestCancellation(r);
        } finally {
            lock.unlock();
        }
    }

    private boolean requestCancellation(Registration r) {
        if (r.scheduler != this || r.snapshot.state() == TimerState.CANCELLING) {
            return false;
        }
        if (r.pending != null) {
            r.pending.cancel(false);
            r.pending = null;
            finish(r, TimerState.CANCELLED, null);
        } else if (r.running != null) {
            r.update(TimerState.CANCELLING, null);
            r.running.cancel();
        } else {
            finish(r, TimerState.CANCELLED, null);
        }
        return true;
    }

    private void finish(Registration r, TimerState state, Throwable failure) {
        r.update(state, failure);
        var scope = r.scope;
        scope.timers.remove(r);
        outstanding--;
        // Terminal handles can be kept by callers without retaining task bodies,
        // scopes/executors or the scheduler. A failure itself may retain module classes.
        r.pending = null;
        r.running = null;
        r.body = null;
        r.scope = null;
        r.scheduler = null;
        if (scope.closed && scope.timers.isEmpty()) {
            scopes.remove(scope);
        }
        changed.signalAll();
    }

    void shutdownScope(TimerScope scope) {
        lock.lock();
        try {
            if (!scope.closed) {
                scope.closed = true;
                for (var registration : List.copyOf(scope.timers)) {
                    requestCancellation(registration);
                }
                scope.workers.shutdown();
                if (scope.timers.isEmpty()) {
                    scopes.remove(scope);
                }
                changed.signalAll();
            }
        } finally {
            lock.unlock();
        }
    }

    public void shutdown() {
        lock.lock();
        try {
            if (!closed) {
                closed = true;
                for (var scope : List.copyOf(scopes)) {
                    shutdownScope(scope);
                }
                timer.shutdown();
                changed.signalAll();
            }
        } finally {
            lock.unlock();
        }
    }

    boolean awaitScope(TimerScope scope, Deadline deadline) throws InterruptedException {
        if (!isClosed(scope)) {
            throw new IllegalStateException("Shutdown the timer scope before waiting");
        }
        // TaskScope rejects reentrant blocking waits from executor workers with unfinished
        // work. The timer control lock is never held while awaiting worker termination.
        if (!scope.workers.awaitIdle(deadline.remaining())) {
            return false;
        }
        lock.lockInterruptibly();
        try {
            while (!scope.timers.isEmpty()) {
                long left = deadline.remainingNanos();
                if (left == 0) {
                    return false;
                }
                changed.awaitNanos(left);
            }
            return true;
        } finally {
            lock.unlock();
        }
    }

    void closeScope(TimerScope scope) {
        var deadline = Deadline.after(limits.shutdownTimeout());
        shutdownScope(scope);
        try {
            if (!awaitScope(scope, deadline)) {
                throw new TimerShutdownException(
                    "Timer scope did not terminate: " + scope.owner(),
                    null
                );
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new TimerShutdownException(
                "Interrupted while closing timer scope " + scope.owner(),
                ex
            );
        }
    }

    /** Seal all scopes and await their retirement, then join only the private control thread. */
    @Override
    public void close() {
        var deadline = Deadline.after(limits.shutdownTimeout());
        List<TimerScope> owned;
        lock.lock();
        try {
            owned = List.copyOf(scopes);
            shutdown();
        } finally {
            lock.unlock();
        }
        try {
            for (var scope : owned) {
                if (!awaitScope(scope, deadline)) {
                    throw new TimerShutdownException(
                        "Timer scope did not terminate: " + scope.owner(),
                        null
                    );
                }
            }
            if (!timer.awaitTermination(deadline.remainingNanos(), TimeUnit.NANOSECONDS)) {
                throw new TimerShutdownException(name + " control thread did not terminate", null);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new TimerShutdownException("Interrupted while closing " + name, ex);
        }
    }

    static final class Registration implements TimerHandle {
        private volatile TimerScheduler scheduler;
        private TimerScope scope;
        private TaskBody<?> body;
        private final long period;
        private final RepeatMode mode;
        private final long id;
        private final NamespacedKey owner;
        private long due, accepted, successful, skipped;
        private ScheduledFuture<?> pending;
        private TaskHandle<?> running;
        private volatile TimerSnapshot snapshot;

        Registration(
            TimerScheduler scheduler,
            TimerScope scope,
            long id,
            TaskBody<?> body,
            long period,
            RepeatMode mode
        ) {
            this.scheduler = scheduler;
            this.scope = scope;
            this.id = id;
            this.owner = scope.owner();
            this.body = body;
            this.period = period;
            this.mode = mode;
            update(TimerState.WAITING, null);
        }

        void update(TimerState state, Throwable failure) {
            snapshot = new TimerSnapshot(id, owner, state, accepted, successful, skipped, failure);
        }

        @Override
        public TimerSnapshot snapshot() {
            return snapshot;
        }

        @Override
        public boolean cancel() {
            var ownerScheduler = scheduler;
            return ownerScheduler != null && ownerScheduler.cancel(this);
        }
    }
}
