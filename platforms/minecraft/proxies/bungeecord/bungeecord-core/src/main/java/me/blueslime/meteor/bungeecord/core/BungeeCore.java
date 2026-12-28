package me.blueslime.meteor.bungeecord.core;

import me.blueslime.meteor.proxy.common.ProxyCore;
import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.runtime.host.PlatformHost;
import net.md_5.bungee.api.plugin.Plugin;

public final class BungeeCore {
    private BungeeCore() {}

    public static PlatformHost.Builder builder(
        Plugin plugin,
        MeteorIdentity identity,
        PlatformHost.SchedulerFactory scheduler
    ) {
        var proxy = plugin.getProxy();
        return ProxyCore.builder(
            new PlatformDescriptor(
                identity,
                PlatformType.BUNGEECORD,
                proxy.getName(),
                proxy.getVersion()
            ),
            plugin.getDataFolder().toPath(),
            MeteorLogger.jul(identity.id(), plugin.getLogger()),
            scheduler
        );
    }
}
