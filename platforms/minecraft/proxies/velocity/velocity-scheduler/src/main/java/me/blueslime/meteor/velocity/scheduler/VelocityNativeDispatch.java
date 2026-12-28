package me.blueslime.meteor.velocity.scheduler;

import me.blueslime.meteor.platforms.api.scheduler.*;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Optional native Velocity async worker lane. No fabricated proxy main thread or ticks. */
public final class VelocityNativeDispatch implements SchedulerDispatch {
    private enum State {
        QUEUED,
        RUNNING,
        RETIRED,
        CANCELLED
    }

    private final VelocityDispatchPort port;
    private final ThreadLocal<Integer> depth = new ThreadLocal<>();

    public VelocityNativeDispatch(VelocityDispatchPort port) {
        this.port = Objects.requireNonNull(port);
    }

    public boolean supports(ExecutionTarget target, ScheduleDelay delay) {
        return target instanceof ExecutionTarget.Async && delay instanceof ScheduleDelay.WallTime;
    }

    public boolean isOn(ExecutionTarget target) {
        return target instanceof ExecutionTarget.Async && depth.get() != null;
    }

    public Ticket dispatch(
        ExecutionTarget target,
        ScheduleDelay delay,
        Runnable run,
        Consumer<Throwable> reject
    ) {
        if (!(target instanceof ExecutionTarget.Async)
            || !(delay instanceof ScheduleDelay.WallTime wall)) {
            throw new UnsupportedOperationException(
                "Velocity native scheduling is async wall-time only"
            );
        }
        var state = new AtomicReference<>(State.QUEUED);
        var ticket = Objects.requireNonNull(
            port.enqueue(
                wall.value(),
                () -> {
                    if (!state.compareAndSet(State.QUEUED, State.RUNNING)) {
                        return;
                    }
                    var prior = depth.get();
                    depth.set(prior == null ? 1 : prior + 1);
                    try {
                        run.run();
                    } finally {
                        state.set(State.RETIRED);
                        if (prior == null) {
                            depth.remove();
                        } else {
                            depth.set(prior);
                        }
                    }
                }
            )
        );
        // Only cancel a queued native task. Never interrupt the running native callback.
        return () -> {
            if (state.compareAndSet(State.QUEUED, State.CANCELLED)) {
                ticket.cancel();
            }
        };
    }
}
