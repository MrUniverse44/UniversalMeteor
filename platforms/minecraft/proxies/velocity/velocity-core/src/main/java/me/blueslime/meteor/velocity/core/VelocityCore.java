package me.blueslime.meteor.velocity.core;

import com.velocitypowered.api.proxy.ProxyServer;
import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.runtime.host.PlatformHost;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import me.blueslime.meteor.proxy.common.ProxyCore;
import me.blueslime.meteor.velocity.scheduler.VelocitySchedulers;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Bootstrap from proxy initialization/shutdown callbacks. No Bukkit-like main-thread requirement.
 */
public final class VelocityCore {
    private VelocityCore() {}

    public static PlatformHost.Builder builder(
        ProxyServer proxy,
        Object plugin,
        Path data,
        MeteorIdentity identity,
        org.slf4j.Logger logger,
        SchedulerLimits limits
    ) {
        Objects.requireNonNull(proxy);
        Objects.requireNonNull(plugin);
        var version = proxy.getVersion();
        var descriptor = new PlatformDescriptor(
            identity,
            PlatformType.VELOCITY,
            version.getName(),
            version.getVersion()
        );
        return ProxyCore.builder(
            descriptor,
            data,
            MeteorLogger.slf4j(identity.id(), logger),
            io -> VelocitySchedulers.virtual(identity.id(), io, limits)
        )
            .feature(VelocityEvents.feature(proxy, plugin));
    }
}
