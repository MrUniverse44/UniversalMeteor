package me.blueslime.meteor.spigot.core;

import me.blueslime.meteor.bukkit.core.BukkitCore;
import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.platforms.api.PlatformType;
import me.blueslime.meteor.platforms.runtime.host.PlatformHost;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import org.bukkit.plugin.Plugin;

public final class SpigotCore {
    private SpigotCore() {}

    public static PlatformHost.Builder builder(
        Plugin plugin,
        MeteorIdentity identity,
        SchedulerLimits limits
    ) {
        return BukkitCore.builder(
            plugin,
            identity,
            PlatformType.SPIGOT,
            plugin.getServer().getBukkitVersion(),
            limits
        );
    }
}
