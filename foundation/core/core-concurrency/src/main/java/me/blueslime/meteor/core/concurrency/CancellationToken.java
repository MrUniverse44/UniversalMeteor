package me.blueslime.meteor.core.concurrency;

import java.util.concurrent.CancellationException;

/** Read-only cooperative cancellation signal. Unlike a Future, it cannot request cancellation. */
@FunctionalInterface
public interface CancellationToken {
    boolean isCancellationRequested();

    default void throwIfCancellationRequested() {
        if (isCancellationRequested()) {
            throw new CancellationException("Meteor task cancellation requested");
        }
    }

    /** Observe cancellation and the current thread's interrupt status without clearing it. */
    default void checkpoint() throws InterruptedException {
        throwIfCancellationRequested();
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Meteor task interrupted");
        }
    }
}
