package me.blueslime.meteor.paper.scheduler;

import me.blueslime.meteor.bukkit.scheduler.BukkitSchedulers;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.TaskExecutor;
import me.blueslime.meteor.platforms.scheduler.*;
import org.bukkit.plugin.Plugin;

/**
 * Paper classic owns region/entity access on its main thread. Uses the common validated native
 * binding.
 */
public final class PaperSchedulers {
    private PaperSchedulers() {}

    public static ManagedPlatformScheduler create(
        Plugin plugin,
        NamespacedKey owner,
        TaskExecutor io,
        SchedulerLimits limits
    ) {
        return BukkitSchedulers.create(plugin, owner, io, limits);
    }
}
