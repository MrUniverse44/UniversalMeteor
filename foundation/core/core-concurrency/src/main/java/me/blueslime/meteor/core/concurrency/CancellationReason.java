package me.blueslime.meteor.core.concurrency;

/** The first cancellation request wins, regardless of later shutdown requests. */
public enum CancellationReason {
    REQUESTED,
    SCOPE_SHUTDOWN,
    EXECUTOR_SHUTDOWN
}
