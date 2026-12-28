package me.blueslime.meteor.velocity.scheduler;

import com.velocitypowered.api.proxy.ProxyServer;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.TaskExecutor;
import me.blueslime.meteor.platforms.scheduler.*;

/** Core virtual async is default. Native Velocity scheduler can be explicitly selected. */
public final class VelocitySchedulers {
    private VelocitySchedulers() {}

    public static ManagedPlatformScheduler virtual(
        NamespacedKey owner,
        TaskExecutor io,
        SchedulerLimits limits
    ) {
        return new ManagedPlatformScheduler(
            new CoreAsyncDispatch(io, owner.child("velocity-async")),
            limits
        );
    }

    public static ManagedPlatformScheduler nativeAsync(
        ProxyServer proxy,
        Object plugin,
        SchedulerLimits limits
    ) {
        return nativeAsync(new VelocityNativePort(proxy, plugin), limits);
    }

    public static ManagedPlatformScheduler nativeAsync(
        VelocityDispatchPort port,
        SchedulerLimits limits
    ) {
        return new ManagedPlatformScheduler(new VelocityNativeDispatch(port), limits);
    }
}
