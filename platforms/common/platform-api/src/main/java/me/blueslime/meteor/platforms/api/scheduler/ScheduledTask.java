package me.blueslime.meteor.platforms.api.scheduler;

import java.util.concurrent.CompletionStage;

public interface ScheduledTask<T> {
    enum State {
        QUEUED,
        RUNNING,
        CANCELLING,
        SUCCEEDED,
        FAILED,
        CANCELLED
    }

    long id();

    ExecutionTarget target();

    State state();

    /** Cancellation of running work is cooperative. Completion waits for body exit. */
    boolean cancel();

    /** Read-only stage: success, execution error, rejection or cancellation. */
    CompletionStage<T> result();
}
