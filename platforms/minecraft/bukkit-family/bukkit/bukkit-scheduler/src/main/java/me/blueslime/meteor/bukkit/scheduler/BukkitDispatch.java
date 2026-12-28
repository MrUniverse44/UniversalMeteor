package me.blueslime.meteor.bukkit.scheduler;

import me.blueslime.meteor.platforms.api.scheduler.*;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/**
 * Classic, single-main-thread Bukkit/Paper only. No implicit conversion of wall time to server
 * ticks.
 */
public final class BukkitDispatch implements SchedulerDispatch {
    private final BukkitDispatchPort port;

    public BukkitDispatch(BukkitDispatchPort port) {
        this.port = Objects.requireNonNull(port);
    }

    public boolean supports(ExecutionTarget target, ScheduleDelay delay) {
        return !(target instanceof ExecutionTarget.Async)
            && (delay instanceof ScheduleDelay.Ticks || delay.isZero());
    }

    public boolean isOn(ExecutionTarget target) {
        return !(target instanceof ExecutionTarget.Async)
            && port.primaryThread()
            && port.available(target);
    }

    public Ticket dispatch(
        ExecutionTarget target,
        ScheduleDelay delay,
        Runnable run,
        Consumer<Throwable> reject
    ) {
        if (!supports(target, delay)) {
            throw new UnsupportedOperationException("Native Bukkit delays are ticks");
        }
        if (!port.enabled()) {
            throw new CancellationException("Plugin disabled");
        }
        long ticks = delay instanceof ScheduleDelay.Ticks t ? t.value() : 0;
        return port.enqueue(
            ticks,
            () -> {
                // Availability is evaluated on the actual main thread, never off-thread.
                try {
                    if (!port.enabled() || !port.primaryThread() || !port.available(target)) {
                        reject.accept(
                            new CancellationException("Native Bukkit target unavailable")
                        );
                        return;
                    }
                } catch (RuntimeException failure) {
                    reject.accept(failure);
                    return;
                }
                run.run();
            }
        );
    }
}
