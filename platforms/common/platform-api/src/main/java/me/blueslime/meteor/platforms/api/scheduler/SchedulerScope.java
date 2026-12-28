package me.blueslime.meteor.platforms.api.scheduler;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.api.QuiescentScope;
import java.time.Duration;
import java.util.Objects;

/** One activation's bounded, separately cancellable work. Never a global owner registry. */
public interface SchedulerScope extends QuiescentScope {
    NamespacedKey owner();

    boolean isClosed();

    int outstanding();

    <T> ScheduledTask<T> schedule(
        ExecutionTarget target,
        ScheduleDelay delay,
        ScheduledWork<T> body
    );

    /**
     * Repeat with fixed delay after successful completion. No overlap or catch-up. The returned
     * task stays outstanding until cancellation or failure.
     */
    ScheduledTask<Void> repeat(
        ExecutionTarget target,
        ScheduleDelay initialDelay,
        ScheduleDelay interval,
        ScheduledWork<Void> body
    );

    default ScheduledTask<Void> repeat(
        ExecutionTarget target,
        ScheduleDelay initialDelay,
        ScheduleDelay interval,
        Runnable work
    ) {
        Objects.requireNonNull(work);
        return repeat(
            target,
            initialDelay,
            interval,
            ignored -> {
                work.run();
                return null;
            }
        );
    }

    default <T> ScheduledTask<T> submit(ExecutionTarget target, ScheduledWork<T> body) {
        return schedule(target, ScheduleDelay.immediate(), body);
    }

    default ScheduledTask<Void> execute(ExecutionTarget target, Runnable work) {
        Objects.requireNonNull(work);
        return submit(
            target,
            ignored -> {
                work.run();
                return null;
            }
        );
    }

    /** Seal admissions and request cancellation without waiting. */
    void shutdown();

    boolean awaitIdle(Duration timeout) throws InterruptedException;

    @Override
    void close();
}
