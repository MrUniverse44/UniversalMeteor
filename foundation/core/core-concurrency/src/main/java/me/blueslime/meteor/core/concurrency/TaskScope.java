package me.blueslime.meteor.core.concurrency;

import me.blueslime.meteor.core.api.NamespacedKey;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * One activation's isolated task ownership. Closing a scope does not close its executor or other
 * scopes.
 */
public final class TaskScope implements AutoCloseable {
    final TaskExecutor executor;
    final Set<TaskExecutor.Job<?>> jobs = new LinkedHashSet<>(); // guarded by executor lock
    boolean closed; // guarded by executor lock
    private final NamespacedKey owner;

    TaskScope(TaskExecutor executor, NamespacedKey owner) {
        this.executor = executor;
        this.owner = Objects.requireNonNull(owner, "owner");
    }

    public NamespacedKey owner() {
        return owner;
    }

    public boolean isClosed() {
        return executor.scopeClosed(this);
    }

    public int outstanding() {
        return executor.scopeOutstanding(this);
    }

    public <T> TaskHandle<T> submit(TaskBody<T> body) {
        return executor.submit(this, body);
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

    /** Seal admission and request cancellation. No wait for task bodies. */
    public void shutdown() {
        executor.shutdownScope(this);
    }

    /** Wait for scope retirement. Caller interruption and timeout do not cancel tasks. */
    public boolean awaitIdle(Duration timeout) throws InterruptedException {
        return executor.awaitScope(this, timeout);
    }

    /** Seal and cancel, then wait up to the executor's shutdown timeout. */
    @Override
    public void close() {
        executor.closeScope(this);
    }
}
