package me.blueslime.meteor.paper.core;

import me.blueslime.meteor.bukkit.core.BukkitCore;
import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.platforms.api.PlatformType;
import me.blueslime.meteor.platforms.runtime.host.PlatformHost;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import org.bukkit.plugin.Plugin;

/** Paper SDK entry point for the non-regionized server. Folia is added separately. */
public final class PaperCore {
    private PaperCore() {}

    public static PlatformHost.Builder builder(
        Plugin plugin,
        MeteorIdentity identity,
        SchedulerLimits limits
    ) {
        return BukkitCore.builder(
            plugin,
            identity,
            PlatformType.PAPER,
            plugin.getServer().getMinecraftVersion(),
            limits
        );
    }
}
