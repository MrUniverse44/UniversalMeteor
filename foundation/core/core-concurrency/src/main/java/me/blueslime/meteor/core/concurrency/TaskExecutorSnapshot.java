package me.blueslime.meteor.core.concurrency;

/** Consistent admission/accounting snapshot. Active includes dispatched tasks not yet retired. */
public record TaskExecutorSnapshot(
    String name,
    TaskExecutor.Kind kind,
    boolean accepting,
    boolean terminated,
    int active,
    int queued,
    TaskLimits limits,
    long accepted,
    long succeeded,
    long failed,
    long cancelled,
    long rejected
) {
    public int outstanding() {
        return active + queued;
    }
}
