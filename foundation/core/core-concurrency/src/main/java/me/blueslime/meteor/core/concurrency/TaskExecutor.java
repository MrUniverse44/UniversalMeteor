package me.blueslime.meteor.core.concurrency;

import me.blueslime.meteor.core.api.NamespacedKey;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Bounded, immediate background execution with FIFO admission and explicit task ownership. I/O uses
 * a virtual thread for each dispatched task. CPU uses a bounded number of platform workers. There
 * is no timer, main-thread emulation, global executor or platform dependency.
 *
 * <p>The lock is solely for admission, dispatch, retirement and cancellation transitions. User
 * bodies and CompletionStage callbacks never run under it.
 */
public final class TaskExecutor implements AutoCloseable {
    public enum Kind {
        IO,
        CPU
    }

    private static final ScopedValue<TaskExecutor> CURRENT = ScopedValue.newInstance();

    private final String name;
    private final Kind kind;
    private final TaskLimits limits;
    private final ExecutorService backend;
    private final TaskLimiter limiter;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    // Sequenced set: FIFO dispatch and constant-time removal of a cancelled queued job.
    private final LinkedHashSet<Job<?>> pending = new LinkedHashSet<>();
    private final Set<Job<?>> jobs = new LinkedHashSet<>();
    private boolean accepting = true;
    private int active;
    private long accepted, succeeded, failed, cancelled, rejected;

    private TaskExecutor(String name, Kind kind, TaskLimits limits) {
        this.name = Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        this.kind = kind;
        this.limits = Objects.requireNonNull(limits, "limits");
        this.limiter = new TaskLimiter(limits.maxOutstanding());
        // Do not inherit arbitrary plugin InheritableThreadLocals into worker threads.
        this.backend = switch (kind) {
        case IO ->
            Executors.newThreadPerTaskExecutor(
                coreThreads(
                    Thread.ofVirtual()
                        .name(name + "-io-", 0)
                        .inheritInheritableThreadLocals(false)
                        .factory()
                )
            );
        case CPU ->
            new ThreadPoolExecutor(
                limits.parallelism(),
                limits.parallelism(),
                0,
                TimeUnit.NANOSECONDS,
                new ArrayBlockingQueue<>(limits.parallelism()),
                coreThreads(
                    Thread.ofPlatform()
                        .name(name + "-cpu-", 0)
                        .daemon(true)
                        .inheritInheritableThreadLocals(false)
                        .factory()
                ),
                new ThreadPoolExecutor.AbortPolicy()
            );
        };
    }

    private static ThreadFactory coreThreads(ThreadFactory factory) {
        return work -> {
            Thread thread = factory.newThread(work);
            thread.setContextClassLoader(TaskExecutor.class.getClassLoader());
            return thread;
        };
    }

    /**
     * Creates a bounded virtual-thread executor for blocking or I/O-oriented tasks.
     */
    public static TaskExecutor io(String name, TaskLimits limits) {
        return new TaskExecutor(name, Kind.IO, limits);
    }

    /**
     * Creates a bounded platform-thread executor for CPU-oriented work.
     */
    public static TaskExecutor cpu(String name, TaskLimits limits) {
        return new TaskExecutor(name, Kind.CPU, limits);
    }

    public TaskLimits limits() {
        return limits;
    }

    /**
     * Creates a separately managed task scope for one activation.
     * Closing a scope retires its work without closing the executor.
     */
    public TaskScope openScope(NamespacedKey owner) {
        Objects.requireNonNull(owner, "owner");
        lock.lock();
        try {
            if (!accepting) {
                throw new RejectedExecutionException(name + " is closed");
            }
            // Scopes are activation instances. Owner keys are diagnostic, not global identities.
            return new TaskScope(this, owner);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Submits cancellable work within the configured admission limits and returns
     * a handle for its eventual outcome.
     */
    public <T> TaskHandle<T> submit(TaskBody<T> body) {
        return submit(null, body);
    }

    public TaskHandle<Void> execute(Runnable work) {
        Objects.requireNonNull(work, "work");
        return submit(
            token -> {
                work.run();
                return null;
            }
        );
    }

    <T> TaskHandle<T> submit(TaskScope scope, TaskBody<T> body) {
        Objects.requireNonNull(body, "body");
        var publications = new ArrayList<Publication<?>>();
        Job<T> job;
        lock.lock();
        try {
            if (!accepting || (scope != null && scope.closed)) {
                rejected++;
                throw new RejectedExecutionException(name + " or task scope is closed");
            }
            var permit = limiter.tryAcquire();
            if (permit.isEmpty()) {
                rejected++;
                throw new RejectedExecutionException(
                    name + " maximum outstanding tasks reached: " + limits.maxOutstanding()
                );
            }
            job = new Job<>(this, ++accepted, scope, body, permit.get());
            jobs.add(job);
            if (scope != null) {
                scope.jobs.add(job);
            }
            pending.addLast(job);
            dispatch(publications);
        } finally {
            lock.unlock();
        }
        publish(publications);
        return job;
    }

    /** Count only physically outstanding jobs, not incomplete dependent stages. */
    public TaskExecutorSnapshot snapshot() {
        lock.lock();
        try {
            return new TaskExecutorSnapshot(
                name,
                kind,
                accepting,
                backend.isTerminated(),
                active,
                pending.size(),
                limits,
                accepted,
                succeeded,
                failed,
                cancelled,
                rejected
            );
        } finally {
            lock.unlock();
        }
    }

    /** Seal admission, cancel queued jobs, interrupt executing jobs, and let wrappers retire. */
    public void shutdown() {
        var publications = new ArrayList<Publication<?>>();
        lock.lock();
        try {
            if (accepting) {
                accepting = false;
                for (var job : List.copyOf(jobs)) {
                    request(job, CancellationReason.EXECUTOR_SHUTDOWN, publications);
                }
                // Never discard dispatched wrappers: each must execute its retirement logic.
                backend.shutdown();
                changed.signalAll();
            }
        } finally {
            lock.unlock();
        }
        publish(publications);
    }

    /**
     * Waits for executor termination for at most the specified duration.
     * The wait must occur outside this executor's own tasks.
     */
    public boolean awaitTermination(Duration timeout) throws InterruptedException {
        long nanos = TaskLimits.nanos(timeout);
        ensureExternalWait();
        return backend.awaitTermination(nanos, TimeUnit.NANOSECONDS);
    }

    @Override
    public void close() {
        ensureExternalWait();
        shutdown();
        try {
            if (!awaitTermination(limits.shutdownTimeout())) {
                throw new TaskShutdownException(
                    name + " did not terminate within " + limits.shutdownTimeout(),
                    null
                );
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new TaskShutdownException("Interrupted while closing " + name, ex);
        }
    }

    private void ensureExternalWait() {
        if (CURRENT.isBound() && CURRENT.get() == this) {
            throw new IllegalStateException(
                "Cannot wait for this executor from its own worker; request shutdown instead"
            );
        }
    }

    boolean scopeClosed(TaskScope scope) {
        lock.lock();
        try {
            return scope.closed || !accepting;
        } finally {
            lock.unlock();
        }
    }

    int scopeOutstanding(TaskScope scope) {
        lock.lock();
        try {
            return scope.jobs.size();
        } finally {
            lock.unlock();
        }
    }

    void shutdownScope(TaskScope scope) {
        var publications = new ArrayList<Publication<?>>();
        lock.lock();
        try {
            if (!scope.closed) {
                scope.closed = true;
                for (var job : List.copyOf(scope.jobs)) {
                    request(job, CancellationReason.SCOPE_SHUTDOWN, publications);
                }
                dispatch(publications);
                changed.signalAll();
            }
        } finally {
            lock.unlock();
        }
        publish(publications);
    }

    boolean awaitScope(TaskScope scope, Duration timeout) throws InterruptedException {
        long nanos = TaskLimits.nanos(timeout);
        lock.lockInterruptibly();
        try {
            if (!scope.jobs.isEmpty()) {
                ensureExternalWait();
            }
            while (!scope.jobs.isEmpty()) {
                if (nanos <= 0) {
                    return false;
                }
                nanos = changed.awaitNanos(nanos);
            }
            return true;
        } finally {
            lock.unlock();
        }
    }

    void closeScope(TaskScope scope) {
        ensureExternalWait();
        shutdownScope(scope);
        try {
            if (!awaitScope(scope, limits.shutdownTimeout())) {
                throw new TaskShutdownException(
                    "Task scope "
                        + scope.owner()
                        + " did not retire within "
                        + limits.shutdownTimeout(),
                    null
                );
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new TaskShutdownException(
                "Interrupted while closing task scope " + scope.owner(),
                ex
            );
        }
    }

    private boolean cancel(Job<?> job) {
        var publications = new ArrayList<Publication<?>>();
        boolean changed;
        lock.lock();
        try {
            changed = request(job, CancellationReason.REQUESTED, publications);
            dispatch(publications);
        } finally {
            lock.unlock();
        }
        publish(publications);
        return changed;
    }

    /**
     * Called under lock. A dispatched task retains capacity until its wrapper actually exits user
     * work.
     */
    private boolean request(
        Job<?> job,
        CancellationReason reason,
        List<Publication<?>> publications
    ) {
        if (job.terminal != null || job.reason != null) {
            return false;
        }
        job.reason = reason;
        if (!job.dispatched) {
            pending.remove(job);
            retireCancelled(job, publications);
        } else if (job.runner != null) {
            // runner is cleared under this same lock before a CPU worker can run unrelated work.
            job.runner.interrupt();
        }
        return true;
    }

    private <T> void retireCancelled(Job<T> job, List<Publication<?>> publications) {
        retire(job, new TaskResult.Cancelled<>(job.reason, null), publications);
    }

    /** Called under lock. Records launch failure as a task failure rather than leaking capacity. */
    private void dispatch(List<Publication<?>> publications) {
        while (accepting && active < limits.parallelism() && !pending.isEmpty()) {
            Job<?> job = pending.removeFirst();
            job.dispatched = true;
            active++;
            try {
                backend.execute(() -> runJob(job));
            } catch (RuntimeException | Error ex) {
                failLaunch(job, ex, publications);
            }
        }
    }

    private <T> void failLaunch(Job<T> job, Throwable cause, List<Publication<?>> publications) {
        retire(job, new TaskResult.Failure<>(cause), publications);
    }

    private <T> void runJob(Job<T> job) {
        // Java 25 lexical binding: active through retirement and inline completion
        // callbacks, automatically restored even if a task or callback throws.
        ScopedValue.where(CURRENT, this).run(() -> runBoundJob(job));
    }

    private <T> void runBoundJob(Job<T> job) {
        try {
            TaskBody<T> body;
            lock.lock();
            try {
                body = job.reason == null ? job.body : null;
                if (body != null) {
                    job.runner = Thread.currentThread();
                }
            } finally {
                lock.unlock();
            }

            T value = null;
            Throwable failure = null;
            if (body != null) {
                try {
                    job.cancellation.checkpoint();
                    value = body.run(job.cancellation);
                } catch (Throwable ex) {
                    failure = ex;
                    if (ex instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                }
            }

            // Reused CPU workers must not keep a module context loader set by its body.
            Thread.currentThread().setContextClassLoader(TaskExecutor.class.getClassLoader());
            var publications = new ArrayList<Publication<?>>();
            lock.lock();
            try {
                job.runner = null;
                TaskResult<T> result = job.reason != null
                    ? new TaskResult.Cancelled<>(job.reason, failure)
                    : failure != null
                        ? new TaskResult.Failure<>(failure)
                        : new TaskResult.Success<>(value);
                retire(job, result, publications);
                dispatch(publications);
            } finally {
                lock.unlock();
            }
            publish(publications);
        } finally {
            // Also undo changes from inline completion continuations.
            Thread.currentThread().setContextClassLoader(TaskExecutor.class.getClassLoader());
        }
    }

    /**
     * Retire before publishing: callbacks may submit more work, and must never take place under the
     * lock.
     */
    private <T> void retire(Job<T> job, TaskResult<T> result, List<Publication<?>> publications) {
        job.terminal = result;
        if (job.dispatched) {
            active--;
        }
        jobs.remove(job);
        if (job.scope != null) {
            job.scope.jobs.remove(job);
        }
        job.body = null;
        job.permit.close();
        switch (result) {
        case TaskResult.Success<T> ignored -> succeeded++;
        case TaskResult.Failure<T> ignored -> failed++;
        case TaskResult.Cancelled<T> ignored -> cancelled++;
        }
        changed.signalAll();
        publications.add(new Publication<>(job, result));
    }

    private record Publication<T>(
        Job<T> job,
        TaskResult<T> result
    ) {
        void publish() {
            job.completion.complete(result);
        }
    }

    private static void publish(List<Publication<?>> publications) {
        for (var publication : publications) {
            publication.publish();
        }
    }

    static final class Job<T> implements TaskHandle<T> {
        private final TaskExecutor executor;
        private final long id;
        private final TaskScope scope;
        private final TaskLimiter.Permit permit;
        private final CompletableFuture<TaskResult<T>> completion = new CompletableFuture<>();
        private final CompletionStage<TaskResult<T>> view = completion.minimalCompletionStage();
        private final CancellationToken cancellation = () -> this.reason != null;
        private volatile CancellationReason reason;
        private volatile boolean dispatched;
        private volatile TaskResult<T> terminal;
        private TaskBody<T> body; // guarded by lock
        private Thread runner; // guarded by lock

        Job(
            TaskExecutor executor,
            long id,
            TaskScope scope,
            TaskBody<T> body,
            TaskLimiter.Permit permit
        ) {
            this.executor = executor;
            this.id = id;
            this.scope = scope;
            this.body = body;
            this.permit = permit;
        }

        @Override
        public long id() {
            return id;
        }

        @Override
        public CancellationToken cancellation() {
            return cancellation;
        }

        @Override
        public boolean cancel() {
            return executor.cancel(this);
        }

        @Override
        public CompletionStage<TaskResult<T>> result() {
            return view;
        }

        @Override
        public Optional<TaskResult<T>> resultNow() {
            return Optional.ofNullable(terminal);
        }

        @Override
        public TaskState state() {
            var result = terminal;
            if (result != null) {
                return switch (result) {
                case TaskResult.Success<T> ignored -> TaskState.SUCCEEDED;
                case TaskResult.Failure<T> ignored -> TaskState.FAILED;
                case TaskResult.Cancelled<T> ignored -> TaskState.CANCELLED;
                };
            }
            if (reason != null) {
                return TaskState.CANCELLING;
            }
            return dispatched ? TaskState.RUNNING : TaskState.QUEUED;
        }

        @Override
        public TaskResult<T> await() throws InterruptedException {
            var result = terminal;
            if (result != null) {
                return result;
            }
            executor.ensureExternalWait();
            try {
                return completion.get();
            } catch (ExecutionException impossible) {
                throw new AssertionError(impossible);
            }
        }

        @Override
        public TaskResult<T> await(Duration timeout) throws InterruptedException, TimeoutException {
            long nanos = TaskLimits.nanos(timeout);
            var result = terminal;
            if (result != null) {
                return result;
            }
            executor.ensureExternalWait();
            try {
                return completion.get(nanos, TimeUnit.NANOSECONDS);
            } catch (ExecutionException impossible) {
                throw new AssertionError(impossible);
            }
        }
    }
}
