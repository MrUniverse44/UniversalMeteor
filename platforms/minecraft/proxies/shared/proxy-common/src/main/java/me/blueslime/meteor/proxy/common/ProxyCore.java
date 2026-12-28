package me.blueslime.meteor.proxy.common;

import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.runtime.host.PlatformHost;
import java.nio.file.Path;

/** Shared proxy composition. A proxy has no universal world/main/entity/region affinity. */
public final class ProxyCore {
    private ProxyCore() {}

    public static PlatformHost.Builder builder(
        PlatformDescriptor descriptor,
        Path directory,
        MeteorLogger logger,
        PlatformHost.SchedulerFactory scheduler
    ) {
        if (descriptor.type() != PlatformType.VELOCITY
            && descriptor.type() != PlatformType.BUNGEECORD
            && descriptor.type() != PlatformType.HYTALE_PROXY) {
            throw new IllegalArgumentException("Not a proxy platform");
        }
        return PlatformHost.builder(descriptor, directory, logger, scheduler);
    }
}
