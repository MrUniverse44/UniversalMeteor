package me.blueslime.meteor.folia.scheduler;

import me.blueslime.meteor.platforms.api.scheduler.*;
import java.util.Objects;
import java.util.function.Consumer;

/** Routes each affinity independently. No fallback to global for missing/retired targets. */
public final class FoliaDispatch implements SchedulerDispatch {
    public interface Port {
        boolean owns(ExecutionTarget target);

        Ticket enqueue(
            ExecutionTarget target,
            long ticks,
            Runnable work,
            Consumer<Throwable> retired
        );
    }

    private final Port port;

    public FoliaDispatch(Port port) {
        this.port = Objects.requireNonNull(port);
    }

    public boolean supports(ExecutionTarget target, ScheduleDelay delay) {
        return !(target instanceof ExecutionTarget.Async)
            && (delay instanceof ScheduleDelay.Ticks || delay.isZero());
    }

    public boolean isOn(ExecutionTarget target) {
        return !(target instanceof ExecutionTarget.Async) && port.owns(target);
    }

    public Ticket dispatch(
        ExecutionTarget target,
        ScheduleDelay delay,
        Runnable run,
        Consumer<Throwable> rejected
    ) {
        if (!supports(target, delay)) {
            throw new UnsupportedOperationException("Folia native lane uses ticks");
        }
        return port.enqueue(
            target,
            delay instanceof ScheduleDelay.Ticks t ? t.value() : 0,
            () -> {
                try {
                    if (!port.owns(target)) {
                        rejected.accept(
                            new java.util.concurrent.CancellationException(
                                "Folia affinity retired"
                            )
                        );
                        return;
                    }
                } catch (RuntimeException ex) {
                    rejected.accept(ex);
                    return;
                }
                run.run();
            },
            rejected
        );
    }
}
