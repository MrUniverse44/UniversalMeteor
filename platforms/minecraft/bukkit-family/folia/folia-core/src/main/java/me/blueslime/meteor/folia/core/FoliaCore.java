package me.blueslime.meteor.folia.core;

import me.blueslime.meteor.bukkit.core.BukkitEvents;
import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.runtime.host.PlatformHost;
import org.bukkit.plugin.Plugin;
import java.util.Objects;

/** Dedicated regionized host. Never constructs a classic Bukkit scheduler. */
public final class FoliaCore {
    private FoliaCore() {}

    public static PlatformHost.Builder builder(
        Plugin plugin,
        MeteorIdentity identity,
        PlatformHost.SchedulerFactory scheduler
    ) {
        Objects.requireNonNull(plugin);
        try {
            Class.forName(
                "io.papermc.paper.threadedregions.RegionizedServer",
                false,
                plugin.getServer().getClass().getClassLoader()
            );
        } catch (ClassNotFoundException ex) {
            throw new UnsupportedOperationException("Folia runtime required", ex);
        }
        var initial = Thread.currentThread();
        var server = plugin.getServer();
        return PlatformHost.builder(
            new PlatformDescriptor(
                identity,
                PlatformType.FOLIA,
                server.getName(),
                server.getBukkitVersion()
            ),
            plugin.getDataFolder().toPath(),
            MeteorLogger.jul(identity.id(), plugin.getLogger()),
            scheduler
        )
            .controlCaller(
                () -> Thread.currentThread() == initial || server.isGlobalTickThread()
            )
            .feature(BukkitEvents.feature(plugin));
    }
}
