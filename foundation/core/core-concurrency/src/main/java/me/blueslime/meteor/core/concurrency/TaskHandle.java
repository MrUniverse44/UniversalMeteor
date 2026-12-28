package me.blueslime.meteor.core.concurrency;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeoutException;

public interface TaskHandle<T> {
    long id();

    TaskState state();

    CancellationToken cancellation();

    /** Request cancellation. Does not imply that the task body has stopped. */
    boolean cancel();

    /**
     * Read-only stage. Every accepted task normally completes with a TaskResult, never
     * exceptionally.
     */
    CompletionStage<TaskResult<T>> result();

    Optional<TaskResult<T>> resultNow();

    /** Interruptible wait. Does not cancel work on interruption or timeout. */
    TaskResult<T> await() throws InterruptedException;

    TaskResult<T> await(Duration timeout) throws InterruptedException, TimeoutException;
}
