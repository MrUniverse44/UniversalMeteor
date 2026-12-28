package me.blueslime.meteor.platforms.scheduler;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.api.scheduler.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.*;

/**
 * Owns admissions, scope retirement and cancellation independently of adapter tickets. Native
 * callbacks may arrive inline, late or concurrently. User code is invoked at most once.
 */
public final class ManagedPlatformScheduler implements PlatformScheduler {
    private final SchedulerDispatch dispatcher;
    private final SchedulerLimits limits;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    private final Set<Scope> scopes = new LinkedHashSet<>();
    private final ThreadLocal<Integer> executionDepth = new ThreadLocal<>();
    private final ThreadLocal<Integer> dispatchDepth = new ThreadLocal<>();
    private boolean sealed, adapterClosed, closingAdapter;
    private int outstanding, dispatches;
    private long sequence;

    public ManagedPlatformScheduler(SchedulerDispatch dispatcher, SchedulerLimits limits) {
        this.dispatcher = Objects.requireNonNull(dispatcher);
        this.limits = Objects.requireNonNull(limits);
    }

    @Override
    public boolean supports(ExecutionTarget target, ScheduleDelay delay) {
        return dispatcher.supports(Objects.requireNonNull(target), Objects.requireNonNull(delay));
    }

    @Override
    public boolean isOn(ExecutionTarget target) {
        return dispatcher.isOn(Objects.requireNonNull(target));
    }

    @Override
    public SchedulerScope openScope(NamespacedKey owner) {
        lock.lock();
        try {
            if (sealed) {
                throw new RejectedExecutionException("Platform scheduler is sealed");
            }
            var scope = new Scope(Objects.requireNonNull(owner));
            scopes.add(scope);
            return scope;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public int outstanding() {
        lock.lock();
        try {
            return outstanding;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void shutdown() {
        List<Job<?>> jobs;
        lock.lock();
        try {
            sealed = true;
            jobs = new ArrayList<>();
            for (var scope : List.copyOf(scopes)) {
                scope.closed = true;
                jobs.addAll(scope.jobs);
                if (scope.jobs.isEmpty() && scope.dispatches == 0) {
                    scopes.remove(scope);
                }
            }
            changed.signalAll();
        } finally {
            lock.unlock();
        }
        jobs.forEach(Job::cancel);
    }

    @Override
    public boolean awaitIdle(Duration timeout) throws InterruptedException {
        return await(null, timeout);
    }

    private boolean await(Scope scope, Duration timeout) throws InterruptedException {
        Objects.requireNonNull(timeout);
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("Negative timeout");
        }
        if (executionDepth.get() != null || dispatchDepth.get() != null) {
            throw new IllegalStateException("Do not join scheduler from its own task");
        }
        long remaining = timeout.toNanos();
        lock.lockInterruptibly();
        try {
            while ((scope == null ? outstanding + dispatches : scope.jobs.size() + scope.dispatches) != 0) {
                if (remaining <= 0) {
                    return false;
                }
                remaining = changed.awaitNanos(remaining);
            }
            return true;
        } finally {
            lock.unlock();
        }
    }

    private void drain(Scope scope) {
        try {
            if (!await(scope, limits.shutdownTimeout())) {
                throw new SchedulerShutdownException(
                    "Platform work remains active; retry shutdown after retirement"
                );
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new SchedulerShutdownException("Interrupted while draining platform work", ex);
        }
    }

    @Override
    public void close() {
        shutdown();
        drain(null);
        lock.lock();
        try {
            if (adapterClosed) {
                return;
            }
            if (closingAdapter) {
                throw new IllegalStateException("Adapter close already in progress");
            }
            closingAdapter = true;
        } finally {
            lock.unlock();
        }
        boolean done = false;
        try {
            dispatcher.close();
            done = true;
        } finally {
            lock.lock();
            try {
                adapterClosed = done;
                closingAdapter = false;
            } finally {
                lock.unlock();
            }
        }
    }

    private <T> ScheduledTask<T> admit(
        Scope scope,
        ExecutionTarget target,
        ScheduleDelay delay,
        ScheduleDelay interval,
        ScheduledWork<T> body
    ) {
        Objects.requireNonNull(body);
        if (interval != null && (interval.isZero() || !supports(target, interval))) {
            throw new IllegalArgumentException("Unsupported or zero repetition interval");
        }
        if (!supports(target, delay)) {
            throw new UnsupportedOperationException(
                "Unsupported execution target/delay: " + target + "/" + delay
            );
        }
        Job<T> job;
        lock.lock();
        try {
            if (sealed || scope.closed) {
                throw new RejectedExecutionException("Platform scheduler/scope sealed");
            }
            if (outstanding >= limits.maxOutstanding()
                || scope.jobs.size() >= limits.maxPerScope()) {
                throw new RejectedExecutionException("Platform scheduler admission limit reached");
            }
            job = new Job<>(++sequence, scope, target, interval, body);
            scope.jobs.add(job);
            outstanding++;
        } finally {
            lock.unlock();
        }
        dispatch(job, delay);
        return job;
    }

    private void dispatch(Job<?> job, ScheduleDelay delay) {
        long generation;
        lock.lock();
        try {
            if (job.state != ScheduledTask.State.QUEUED) {
                return;
            }
            // A shutdown may have sealed admission before it reaches this job.
            generation = job.generation;
            dispatches++;
            job.scope.dispatches++;
        } finally {
            lock.unlock();
        }
        Integer previous = dispatchDepth.get();
        dispatchDepth.set(previous == null ? 1 : previous + 1);
        try {
            job.attach(
                generation,
                Objects.requireNonNull(
                    dispatcher.dispatch(
                        job.target,
                        delay,
                        () -> job.run(generation),
                        error -> job.reject(generation, error)
                    ),
                    "dispatch ticket"
                )
            );
        } catch (RuntimeException ex) {
            job.reject(generation, ex);
        } catch (Error ex) {
            job.reject(generation, ex);
            throw ex;
        } finally {
            if (previous == null) {
                dispatchDepth.remove();
            } else {
                dispatchDepth.set(previous);
            }
            lock.lock();
            try {
                dispatches--;
                job.scope.dispatches--;
                if (job.scope.closed && job.scope.jobs.isEmpty() && job.scope.dispatches == 0) {
                    scopes.remove(job.scope);
                }
                changed.signalAll();
            } finally {
                lock.unlock();
            }
        }
    }

    private void retire(Job<?> job) { // lock held, exactly once
        job.scope.jobs.remove(job);
        outstanding--;
        if (job.scope.closed && job.scope.jobs.isEmpty() && job.scope.dispatches == 0) {
            scopes.remove(job.scope);
        }
        changed.signalAll();
    }

    private static void cancelTicket(SchedulerDispatch.Ticket ticket) {
        if (ticket != null) {
            try {
                ticket.cancel();
            } catch (RuntimeException ignored) {
                // The admission gate still prevents late callbacks from accessing user work.
            }
        }
    }

    private final class Scope implements SchedulerScope {
        private final NamespacedKey owner;
        private final Set<Job<?>> jobs = new LinkedHashSet<>();
        private boolean closed;
        private int dispatches;

        Scope(NamespacedKey owner) {
            this.owner = owner;
        }

        @Override
        public NamespacedKey owner() {
            return owner;
        }

        @Override
        public boolean isClosed() {
            lock.lock();
            try {
                return closed;
            } finally {
                lock.unlock();
            }
        }

        @Override
        public int outstanding() {
            lock.lock();
            try {
                return jobs.size();
            } finally {
                lock.unlock();
            }
        }

        @Override
        public <T> ScheduledTask<T> schedule(
            ExecutionTarget target,
            ScheduleDelay delay,
            ScheduledWork<T> body
        ) {
            return admit(this, target, delay, null, body);
        }

        @Override
        public ScheduledTask<Void> repeat(
            ExecutionTarget target,
            ScheduleDelay initialDelay,
            ScheduleDelay interval,
            ScheduledWork<Void> body
        ) {
            return admit(this, target, initialDelay, Objects.requireNonNull(interval), body);
        }

        @Override
        public void shutdown() {
            List<Job<?>> copy;
            lock.lock();
            try {
                closed = true;
                copy = List.copyOf(jobs);
                if (jobs.isEmpty() && dispatches == 0) {
                    scopes.remove(this);
                }
            } finally {
                lock.unlock();
            }
            copy.forEach(Job::cancel);
        }

        @Override
        public boolean awaitIdle(Duration timeout) throws InterruptedException {
            return await(this, timeout);
        }

        @Override
        public void close() {
            shutdown();
            drain(this);
        }
    }

    private final class Job<T> implements ScheduledTask<T> {
        private final long id;
        private final Scope scope;
        private final ExecutionTarget target;
        private final ScheduleDelay interval;
        private long generation = 1; // lock held, identifies the current dispatch
        private final CompletableFuture<T> completion = new CompletableFuture<>();
        private final CompletionStage<T> view = completion.minimalCompletionStage();
        private volatile State state = State.QUEUED;
        private ScheduledWork<T> body; // lock held
        private SchedulerDispatch.Ticket ticket; // lock held

        Job(
            long id,
            Scope scope,
            ExecutionTarget target,
            ScheduleDelay interval,
            ScheduledWork<T> body
        ) {
            this.id = id;
            this.scope = scope;
            this.target = target;
            this.interval = interval;
            this.body = body;
        }

        @Override
        public long id() {
            return id;
        }

        @Override
        public ExecutionTarget target() {
            return target;
        }

        @Override
        public State state() {
            return state;
        }

        @Override
        public CompletionStage<T> result() {
            return view;
        }

        void attach(long expected, SchedulerDispatch.Ticket value) {
            boolean cancel;
            lock.lock();
            try {
                cancel = generation != expected
                    || state == State.CANCELLED
                    || state == State.CANCELLING;
                if (!cancel && (state == State.QUEUED || state == State.RUNNING)) {
                    ticket = value;
                }
            } finally {
                lock.unlock();
            }
            if (cancel) {
                cancelTicket(value);
            }
        }

        @Override
        public boolean cancel() {
            SchedulerDispatch.Ticket pendingTicket;
            boolean terminal;
            lock.lock();
            try {
                if (state != State.QUEUED && state != State.RUNNING) {
                    return false;
                }
                terminal = state == State.QUEUED;
                pendingTicket = ticket;
                ticket = null;
                if (terminal) {
                    state = State.CANCELLED;
                    body = null;
                    retire(this);
                } else {
                    state = State.CANCELLING;
                }
            } finally {
                lock.unlock();
            }
            cancelTicket(pendingTicket);
            if (terminal) {
                completion.completeExceptionally(
                    new CancellationException("Platform task cancelled")
                );
            }
            return true;
        }

        void reject(long expected, Throwable error) {
            Objects.requireNonNull(error);
            lock.lock();
            try {
                if (state != State.QUEUED || generation != expected) {
                    return;
                }
                state = State.FAILED;
                body = null;
                ticket = null;
                retire(this);
            } finally {
                lock.unlock();
            }
            completion.completeExceptionally(error);
        }

        void run(long expected) {
            ScheduledWork<T> action;
            boolean cancelled;
            lock.lock();
            try {
                if (state != State.QUEUED || generation != expected) {
                    return;
                }
                cancelled = sealed || scope.closed;
                action = body;
                if (interval == null || cancelled) {
                    body = null;
                }
                if (cancelled) {
                    state = State.CANCELLED;
                    ticket = null;
                    retire(this);
                } else {
                    state = State.RUNNING;
                }
            } finally {
                lock.unlock();
            }
            if (cancelled) {
                completion.completeExceptionally(
                    new CancellationException("Platform scope shutdown")
                );
                return;
            }
            T value = null;
            Throwable failure = null;
            Integer prior = executionDepth.get();
            executionDepth.set(prior == null ? 1 : prior + 1);
            try {
                value = action.run(() -> state == State.CANCELLING || state == State.CANCELLED);
            } catch (Throwable ex) {
                failure = ex;
            } finally {
                if (prior == null) {
                    executionDepth.remove();
                } else {
                    executionDepth.set(prior);
                }
            }
            boolean repeat;
            lock.lock();
            try {
                cancelled = state == State.CANCELLING || sealed || scope.closed;
                repeat = !cancelled && failure == null && interval != null;
                ticket = null;
                if (repeat) {
                    generation++;
                    state = State.QUEUED;
                } else {
                    body = null;
                    state = cancelled
                        ? State.CANCELLED
                        : failure == null ? State.SUCCEEDED : State.FAILED;
                    retire(this);
                }
            } finally {
                lock.unlock();
            }
            if (repeat) {
                dispatch(this, interval);
                return;
            }
            if (cancelled) {
                var ex = new CancellationException("Platform task cancelled after retirement");
                if (failure != null) {
                    ex.initCause(failure);
                }
                completion.completeExceptionally(ex);
            } else if (failure != null) {
                completion.completeExceptionally(failure);
            } else {
                completion.complete(value);
            }
        }
    }
}
