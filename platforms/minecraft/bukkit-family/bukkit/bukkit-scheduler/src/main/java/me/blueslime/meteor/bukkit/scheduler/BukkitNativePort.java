package me.blueslime.meteor.bukkit.scheduler;

import me.blueslime.meteor.platforms.api.scheduler.*;
import org.bukkit.plugin.Plugin;
import java.util.Objects;

/** SDK binding. No static Bukkit singleton or world/chunk loading as a side effect. */
public final class BukkitNativePort implements BukkitDispatchPort {
    private final Plugin plugin;

    public BukkitNativePort(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin);
        BukkitSchedulers.requireClassic(plugin);
    }

    public boolean primaryThread() {
        return plugin.getServer().isPrimaryThread();
    }

    public boolean enabled() {
        return plugin.isEnabled();
    }

    public boolean available(ExecutionTarget target) {
        if (!primaryThread()) {
            return false;
        }
        var server = plugin.getServer();
        return switch (target) {
        case ExecutionTarget.Global ignored -> true;
        case ExecutionTarget.Async ignored -> false;
        case ExecutionTarget.Entity(var id) -> {
            var entity = server.getEntity(id);
            yield entity != null && entity.isValid();
        }
        case ExecutionTarget.Region(var world, var x, var z) ->
            server.getWorlds().stream()
                .anyMatch(
                    w -> w.getKey().toString().equals(world.toString())
                        && w.isChunkLoaded(x, z)
                );
        };
    }

    public SchedulerDispatch.Ticket enqueue(long ticks, Runnable work) {
        var scheduler = plugin.getServer().getScheduler();
        var ticket = ticks == 0
            ? scheduler.runTask(plugin, work)
            : scheduler.runTaskLater(plugin, work, ticks);
        return ticket::cancel;
    }
}
