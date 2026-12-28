package me.blueslime.meteor.folia.scheduler;

import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import org.bukkit.*;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Explicit entity/world bindings: no async world load or global UUID entity lookup. */
public final class FoliaNativePort implements FoliaDispatch.Port {
    private final Plugin plugin;
    private final ConcurrentMap<UUID, WeakReference<Entity>> entities = new ConcurrentHashMap<>();
    private final ConcurrentMap<NamespacedKey, World> worlds = new ConcurrentHashMap<>();

    public FoliaNativePort(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin);
    }

    /** Call from an owning entity callback. */
    public void bind(Entity entity) {
        if (!plugin.getServer().isOwnedByCurrentRegion(entity)) {
            throw new IllegalStateException("Entity affinity required");
        }
        entities.put(entity.getUniqueId(), new WeakReference<>(entity));
    }

    public void unbind(Entity entity) {
        entities.computeIfPresent(
            entity.getUniqueId(),
            (id, old) -> old.get() == entity ? null : old
        );
    }

    public void bind(World world) {
        worlds.put(NamespacedKey.parse(world.getKey().toString()), world);
    }

    public void unbind(World world) {
        worlds.remove(NamespacedKey.parse(world.getKey().toString()), world);
    }

    private Entity entity(UUID id) {
        var ref = entities.get(id);
        var e = ref == null ? null : ref.get();
        if (e == null && ref != null) {
            entities.remove(id, ref);
        }
        return e;
    }

    public Optional<Entity> ownedEntity(UUID id) {
        var e = entity(id);
        return e != null && plugin.getServer().isOwnedByCurrentRegion(e) && e.isValid()
            ? Optional.of(e)
            : Optional.empty();
    }

    public boolean owns(ExecutionTarget target) {
        var s = plugin.getServer();
        if (!plugin.isEnabled()) {
            return false;
        }
        return switch (target) {
        case ExecutionTarget.Global g -> s.isGlobalTickThread();
        case ExecutionTarget.Region r -> {
            var w = worlds.get(r.world());
            yield w != null
                && s.isOwnedByCurrentRegion(w, r.chunkX(), r.chunkZ())
                && w.isChunkLoaded(r.chunkX(), r.chunkZ());
        }
        case ExecutionTarget.Entity e -> {
            var n = entity(e.id());
            yield n != null && s.isOwnedByCurrentRegion(n) && n.isValid();
        }
        case ExecutionTarget.Async a -> false;
        };
    }

    public SchedulerDispatch.Ticket enqueue(
        ExecutionTarget target,
        long ticks,
        Runnable work,
        Consumer<Throwable> retired
    ) {
        if (!plugin.isEnabled()) {
            throw new CancellationException("Plugin disabled");
        }
        var s = plugin.getServer();
        Consumer<ScheduledTask> callback = t -> work.run();
        ScheduledTask task = switch (target) {
        case ExecutionTarget.Global g ->
            ticks == 0
                ? s.getGlobalRegionScheduler().run(plugin, callback)
                : s.getGlobalRegionScheduler()
                    .runDelayed(plugin, callback, ticks);
        case ExecutionTarget.Region r -> {
            var w = worlds.get(r.world());
            if (w == null) {
                throw new CancellationException("Unknown world");
            }
            yield ticks == 0
                ? s.getRegionScheduler()
                    .run(plugin, w, r.chunkX(), r.chunkZ(), callback)
                : s.getRegionScheduler()
                    .runDelayed(
                        plugin,
                        w,
                        r.chunkX(),
                        r.chunkZ(),
                        callback,
                        ticks
                    );
        }
        case ExecutionTarget.Entity e -> {
            var n = entity(e.id());
            if (n == null) {
                throw new CancellationException("Unbound entity");
            }
            Runnable onRetired = () -> retired.accept(new CancellationException("Entity retired"));
            yield ticks == 0
                ? n.getScheduler().run(plugin, callback, onRetired)
                : n.getScheduler().runDelayed(plugin, callback, onRetired, ticks);
        }
        case ExecutionTarget.Async a ->
            throw new UnsupportedOperationException("Use Core async");
        };
        if (task == null) {
            throw new CancellationException("Entity already retired");
        }
        return task::cancel;
    }

    public void clear() {
        entities.clear();
        worlds.clear();
    }
}
