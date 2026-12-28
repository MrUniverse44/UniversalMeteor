package me.blueslime.meteor.bukkit.worlds;

import me.blueslime.meteor.bukkit.scheduler.BukkitSchedulers;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.api.scheduler.*;
import org.bukkit.HeightMap;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.util.Objects;
import java.util.concurrent.CancellationException;

/**
 * Experimental classic Bukkit loaded-chunk access. Native objects stay inside a scheduler task, and
 * affinity and loaded status are checked again on execution. No load or generation call. Do not
 * construct on Folia until a Folia-specific native port has server validation.
 */
public final class BukkitWorlds implements AutoCloseable {
    public record Apply(
        boolean conflict,
        int changed
    ) {}

    /**
     * Some setter calls succeeded before a native failure. Even the failing setter may have side
     * effects.
     */
    public static final class PartialPatchException extends RuntimeException {
        private final int completed;

        PartialPatchException(int completed, Throwable failure) {
            super(
                "Native patch failed after "
                    + completed
                    + " completed setters; re-read before retry",
                failure
            );
            this.completed = completed;
        }

        public int completed() {
            return completed;
        }
    }

    interface NativeChunk {
        int height(int x, int z);

        int minHeight();

        int maxHeight();

        String material(ChunkPatch.Position p);

        void set(ChunkPatch.Position p, ChunkPatch.Material material);
    }

    @FunctionalInterface
    interface Port {
        NativeChunk loaded(ChunkRef ref);
    }

    private final PlatformScheduler scheduler;
    private final SchedulerScope scope;
    private final Port port;

    /** Construct during plugin setup on the primary thread, with the actual classic scheduler. */
    public static BukkitWorlds classic(
        Plugin plugin,
        PlatformScheduler scheduler,
        NamespacedKey owner
    ) {
        Objects.requireNonNull(plugin);
        BukkitSchedulers.requireClassic(plugin);
        return new BukkitWorlds(
            scheduler,
            owner,
            ref -> {
                if (!plugin.isEnabled() || !plugin.getServer().isPrimaryThread()) {
                    throw new CancellationException("Classic Bukkit thread unavailable");
                }
                World world = plugin.getServer().getWorld(ref.worldId());
                if (world == null
                    || !world.getKey().toString().equals(ref.world().toString())
                    || !world.isChunkLoaded(ref.chunkX(), ref.chunkZ())) {
                    throw new CancellationException("World replaced or chunk unloaded");
                }
                return new NativeChunk() {
                    @Override
                    public int height(int x, int z) {
                        return world.getHighestBlockYAt(
                            ref.x(x),
                            ref.z(z),
                            HeightMap.MOTION_BLOCKING
                        );
                    }

                    @Override
                    public int minHeight() {
                        return world.getMinHeight();
                    }

                    @Override
                    public int maxHeight() {
                        return world.getMaxHeight();
                    }

                    @Override
                    public String material(ChunkPatch.Position p) {
                        return world.getBlockAt(ref.x(p.localX()), p.y(), ref.z(p.localZ()))
                            .getType()
                            .name();
                    }

                    @Override
                    public void set(ChunkPatch.Position p, ChunkPatch.Material material) {
                        world.getBlockAt(ref.x(p.localX()), p.y(), ref.z(p.localZ()))
                            .setType(org.bukkit.Material.valueOf(material.name()), false);
                    }
                };
            }
        );
    }

    BukkitWorlds(PlatformScheduler scheduler, NamespacedKey owner, Port port) {
        this.scheduler = Objects.requireNonNull(scheduler);
        this.port = Objects.requireNonNull(port);
        this.scope = scheduler.openScope(Objects.requireNonNull(owner));
    }

    public ScheduledTask<ChunkHeights> heights(ChunkRef ref) {
        Objects.requireNonNull(ref);
        return scope.submit(
            ref.target(),
            token -> {
                token.checkpoint();
                var chunk = checked(ref);
                int[] heights = new int[256];
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        token.checkpoint();
                        heights[z * 16 + x] = chunk.height(x, z);
                    }
                }
                return new ChunkHeights(ref, heights);
            }
        );
    }

    /**
     * Compare all expected types and height limits before mutation. Not a transactional world edit.
     * After the mutation starts, cancellation does not interrupt the bounded setter loop. A
     * cancelled result may correspond to applied changes. Re-read before retrying.
     */
    public ScheduledTask<Apply> apply(ChunkPatch patch) {
        Objects.requireNonNull(patch);
        return scope.submit(
            patch.chunk().target(),
            token -> {
                token.checkpoint();
                var chunk = checked(patch.chunk());
                int min = chunk.minHeight(), max = chunk.maxHeight();
                for (var change : patch.changes()) {
                    int y = change.position().y();
                    if (y < min || y >= max) {
                        throw new IllegalArgumentException("Y outside actual world height");
                    }
                }
                for (var change : patch.changes()) {
                    if (!chunk.material(change.position()).equals(change.expected().name())) {
                        return new Apply(true, 0);
                    }
                }
                token.checkpoint();
                int changed = 0;
                try {
                    for (var change : patch.changes()) {
                        chunk.set(change.position(), change.replacement());
                        changed++;
                    }
                } catch (RuntimeException nativeFailure) {
                    throw new PartialPatchException(changed, nativeFailure);
                }
                return new Apply(false, changed);
            }
        );
    }

    private NativeChunk checked(ChunkRef ref) {
        if (!scheduler.isOn(ref.target())) {
            throw new CancellationException("Exact chunk affinity unavailable");
        }
        return Objects.requireNonNull(port.loaded(ref));
    }

    public void shutdown() {
        scope.shutdown();
    }

    @Override
    public void close() {
        scope.close();
    }
}
