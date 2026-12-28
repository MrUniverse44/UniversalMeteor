package me.blueslime.meteor.bukkit.scheduler;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.TaskExecutor;
import me.blueslime.meteor.platforms.api.scheduler.ExecutionTarget;
import me.blueslime.meteor.platforms.scheduler.*;
import org.bukkit.plugin.Plugin;
import java.util.Map;

/**
 * Classic native lane + bounded Core virtual-thread I/O. Folia is deliberately not aliased here.
 */
public final class BukkitSchedulers {
    private BukkitSchedulers() {}

    public static void requireClassic(Plugin plugin) {
        try {
            Class.forName(
                "io.papermc.paper.threadedregions.RegionizedServer",
                false,
                plugin.getServer().getClass().getClassLoader()
            );
            throw new UnsupportedOperationException(
                "Folia requires its dedicated region/entity adapter"
            );
        } catch (ClassNotFoundException ignored) {}
    }

    public static ManagedPlatformScheduler create(
        Plugin plugin,
        NamespacedKey owner,
        TaskExecutor io,
        SchedulerLimits limits
    ) {
        return create(new BukkitNativePort(plugin), owner, io, limits);
    }

    public static ManagedPlatformScheduler create(
        BukkitDispatchPort port,
        NamespacedKey owner,
        TaskExecutor io,
        SchedulerLimits limits
    ) {
        var nativeDispatch = new BukkitDispatch(port);
        var async = new CoreAsyncDispatch(io, owner.child("async"));
        return new ManagedPlatformScheduler(
            new RoutingSchedulerDispatch(
                Map.of(
                    ExecutionTarget.Kind.GLOBAL,
                    nativeDispatch,
                    ExecutionTarget.Kind.REGION,
                    nativeDispatch,
                    ExecutionTarget.Kind.ENTITY,
                    nativeDispatch,
                    ExecutionTarget.Kind.ASYNC,
                    async
                )
            ),
            limits
        );
    }
}
