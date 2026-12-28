package me.blueslime.meteor.bukkit.core;

import me.blueslime.meteor.bukkit.scheduler.BukkitSchedulers;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import org.bukkit.plugin.Plugin;
import java.util.Objects;

/** Bootstrap from an actual plugin on its Bukkit main control thread. */
public final class BukkitCore {
    private BukkitCore() {}

    public static PlatformHost.Builder builder(Plugin plugin, MeteorIdentity identity) {
        return builder(
            plugin,
            identity,
            PlatformType.BUKKIT,
            plugin.getServer().getBukkitVersion(),
            SchedulerLimits.of(256, 64)
        );
    }

    public static PlatformHost.Builder builder(
        Plugin plugin,
        MeteorIdentity identity,
        PlatformType type,
        String version,
        SchedulerLimits limits
    ) {
        Objects.requireNonNull(plugin);
        BukkitSchedulers.requireClassic(plugin);
        if (type != PlatformType.BUKKIT
            && type != PlatformType.SPIGOT
            && type != PlatformType.PAPER) {
            throw new IllegalArgumentException("Classic Bukkit platform type required");
        }
        var d = new PlatformDescriptor(identity, type, plugin.getServer().getName(), version);
        return PlatformHost.builder(
            d,
            plugin.getDataFolder().toPath(),
            MeteorLogger.jul(identity.id(), plugin.getLogger()),
            io -> BukkitSchedulers.create(plugin, identity.id(), io, limits)
        )
            .controlCaller(() -> plugin.getServer().isPrimaryThread())
            .feature(BukkitEvents.feature(plugin));
    }
}
