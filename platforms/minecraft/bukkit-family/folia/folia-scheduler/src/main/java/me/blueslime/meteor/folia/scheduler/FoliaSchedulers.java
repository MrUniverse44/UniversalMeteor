package me.blueslime.meteor.folia.scheduler;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.TaskExecutor;
import me.blueslime.meteor.platforms.api.scheduler.ExecutionTarget;
import me.blueslime.meteor.platforms.scheduler.*;
import java.util.Map;

public final class FoliaSchedulers {
    private FoliaSchedulers() {}

    public static ManagedPlatformScheduler create(
        FoliaDispatch.Port port,
        NamespacedKey owner,
        TaskExecutor io,
        SchedulerLimits limits
    ) {
        var nativeLane = new FoliaDispatch(port);
        return new ManagedPlatformScheduler(
            new RoutingSchedulerDispatch(
                Map.of(
                    ExecutionTarget.Kind.GLOBAL,
                    nativeLane,
                    ExecutionTarget.Kind.REGION,
                    nativeLane,
                    ExecutionTarget.Kind.ENTITY,
                    nativeLane,
                    ExecutionTarget.Kind.ASYNC,
                    new CoreAsyncDispatch(io, owner.child("async"))
                )
            ),
            limits
        );
    }
}
