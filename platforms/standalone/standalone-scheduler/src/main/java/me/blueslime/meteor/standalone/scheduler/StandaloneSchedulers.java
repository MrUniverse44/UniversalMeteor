package me.blueslime.meteor.standalone.scheduler;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.TaskExecutor;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.scheduler.*;
import java.util.Map;
import java.util.Objects;

public final class StandaloneSchedulers {
    private StandaloneSchedulers() {}

    /** Borrows the Core executor. The managed scheduler owns only its lanes and scopes. */
    public static ManagedPlatformScheduler create(
        NamespacedKey owner,
        TaskExecutor io,
        SchedulerLimits limits
    ) {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(io);
        Objects.requireNonNull(limits);
        var global = new StandaloneGlobalDispatch(owner.toString(), limits.shutdownTimeout());
        try {
            var async = new CoreAsyncDispatch(io, owner.child("async"));
            return new ManagedPlatformScheduler(
                new RoutingSchedulerDispatch(
                    Map.of(
                        ExecutionTarget.Kind.GLOBAL,
                        global,
                        ExecutionTarget.Kind.ASYNC,
                        async
                    )
                ),
                limits
            );
        } catch (RuntimeException ex) {
            try {
                global.close();
            } catch (RuntimeException cleanup) {
                ex.addSuppressed(cleanup);
            }
            throw ex;
        }
    }
}
