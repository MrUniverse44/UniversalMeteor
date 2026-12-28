package me.blueslime.meteor.platforms.api.scheduler;

import java.util.function.Consumer;

/**
 * Trusted native adapter SPI. Submit without blocking for execution. Exactly one callback must
 * occur unless the ticket is cancelled (positive delays must not run inline): run on the requested
 * affinity, or reject (including retired entity, missing world/region, and host shutdown). No
 * fallback from entity/region to global or asynchronous execution.
 */
public interface SchedulerDispatch extends AutoCloseable {
    boolean supports(ExecutionTarget target, ScheduleDelay delay);

    boolean isOn(ExecutionTarget target);

    Ticket dispatch(
        ExecutionTarget target,
        ScheduleDelay delay,
        Runnable run,
        Consumer<Throwable> reject
    );

    /** Best effort removal of queued adapter work. Must never interrupt a native server thread. */
    @FunctionalInterface
    interface Ticket {
        void cancel();
    }

    /** Called after the managed scheduler has drained accepted user work. */
    @Override
    default void close() {}
}
