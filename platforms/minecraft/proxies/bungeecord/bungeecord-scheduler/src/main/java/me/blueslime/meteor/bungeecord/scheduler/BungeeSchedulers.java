package me.blueslime.meteor.bungeecord.scheduler;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.TaskExecutor;
import me.blueslime.meteor.platforms.scheduler.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import net.md_5.bungee.api.plugin.Plugin;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Core virtual async default, opt-in Bungee wall-time dispatch. Never a proxy main thread. */
public final class BungeeSchedulers {
    private BungeeSchedulers() {}

    public static ManagedPlatformScheduler virtual(
        NamespacedKey owner,
        TaskExecutor io,
        SchedulerLimits limits
    ) {
        return new ManagedPlatformScheduler(
            new CoreAsyncDispatch(io, owner.child("bungee-async")),
            limits
        );
    }

    public static ManagedPlatformScheduler nativeAsync(Plugin plugin, SchedulerLimits limits) {
        return new ManagedPlatformScheduler(
            new SchedulerDispatch() {
                final ThreadLocal<Boolean> active = new ThreadLocal<>();

                public boolean supports(ExecutionTarget t, ScheduleDelay d) {
                    return t instanceof ExecutionTarget.Async
                        && d instanceof ScheduleDelay.WallTime;
                }

                public boolean isOn(ExecutionTarget t) {
                    return t instanceof ExecutionTarget.Async
                        && Boolean.TRUE.equals(active.get());
                }

                public Ticket dispatch(
                    ExecutionTarget t,
                    ScheduleDelay d,
                    Runnable run,
                    Consumer<Throwable> reject
                ) {
                    if (!supports(t, d)) {
                        throw new UnsupportedOperationException("Proxy async wall-time only");
                    }
                    var claimed = new AtomicBoolean();
                    var task = plugin.getProxy()
                        .getScheduler()
                        .schedule(
                            plugin,
                            () -> {
                                if (!claimed.compareAndSet(false, true)) {
                                    return;
                                }
                                active.set(true);
                                try {
                                    run.run();
                                } finally {
                                    active.remove();
                                }
                            },
                            ((ScheduleDelay.WallTime) d).value().toNanos(),
                            TimeUnit.NANOSECONDS
                        );
                    return () -> {
                        if (claimed.compareAndSet(false, true)) {
                            task.cancel();
                        }
                    };
                }
            },
            limits
        );
    }
}
