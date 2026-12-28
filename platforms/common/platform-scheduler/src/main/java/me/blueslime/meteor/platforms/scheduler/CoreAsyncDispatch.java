package me.blueslime.meteor.platforms.scheduler;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Real-wall-time asynchronous dispatch using a Core task scope and bounded admission upstream. */
public final class CoreAsyncDispatch implements SchedulerDispatch {
    private final TaskScope workers;
    private final ScheduledThreadPoolExecutor timer;
    private final ThreadLocal<Boolean> affinity = new ThreadLocal<>();

    /** The caller owns the executor. This adapter owns only its scope and delay queue. */
    public CoreAsyncDispatch(TaskExecutor executor, NamespacedKey owner) {
        workers = Objects.requireNonNull(executor).openScope(Objects.requireNonNull(owner));
        timer = new ScheduledThreadPoolExecutor(
            1,
            Thread.ofPlatform().daemon().name("meteor-platform-delay-", 0).factory()
        );
        timer.setRemoveOnCancelPolicy(true);
        timer.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    @Override
    public boolean supports(ExecutionTarget target, ScheduleDelay delay) {
        return target instanceof ExecutionTarget.Async && delay instanceof ScheduleDelay.WallTime;
    }

    @Override
    public boolean isOn(ExecutionTarget target) {
        return target instanceof ExecutionTarget.Async && Boolean.TRUE.equals(affinity.get());
    }

    @Override
    public Ticket dispatch(
        ExecutionTarget target,
        ScheduleDelay delay,
        Runnable run,
        Consumer<Throwable> reject
    ) {
        if (!(target instanceof ExecutionTarget.Async)
            || !(delay instanceof ScheduleDelay.WallTime wall)) {
            throw new UnsupportedOperationException("Core async dispatch only supports wall time");
        }
        var submission = new Submission(run, reject);
        if (wall.value().isZero()) {
            submission.submit();
        } else {
            submission.delay = timer.schedule(
                submission::submit,
                wall.value().toNanos(),
                TimeUnit.NANOSECONDS
            );
        }
        return submission::cancel;
    }

    @Override
    public void close() {
        timer.shutdownNow();
        workers.close();
    }

    private final class Submission {
        final Runnable run;
        final Consumer<Throwable> reject;
        volatile Future<?> delay;
        private boolean cancelled;

        Submission(Runnable run, Consumer<Throwable> reject) {
            this.run = run;
            this.reject = reject;
        }

        void submit() {
            TaskHandle<Void> task;
            try {
                synchronized (this) {
                    if (cancelled) {
                        return;
                    }
                    task = workers.execute(
                        () -> {
                            affinity.set(true);
                            try {
                                run.run();
                            } finally {
                                affinity.remove();
                            }
                        }
                    );
                }
                task.result()
                    .whenComplete(
                        (result, error) -> {
                            if (error != null) {
                                reject.accept(error);
                            } else if (result instanceof TaskResult.Failure<?> f) {
                                reject.accept(f.cause());
                            } else if (result instanceof TaskResult.Cancelled<?>) {
                                reject.accept(
                                    new CancellationException("Core scope cancelled")
                                );
                            }
                        }
                    );
            } catch (RuntimeException ex) {
                reject.accept(ex);
            }
        }

        void cancel() {
            Future<?> timeout;
            synchronized (this) {
                cancelled = true;
                timeout = delay;
            }
            if (timeout != null) {
                timeout.cancel(false);
            }
            // Do not interrupt a running callback. ManagedPlatformScheduler has already
            // gated the user task. A queued core wrapper harmlessly exits when dispatched.
        }
    }
}
