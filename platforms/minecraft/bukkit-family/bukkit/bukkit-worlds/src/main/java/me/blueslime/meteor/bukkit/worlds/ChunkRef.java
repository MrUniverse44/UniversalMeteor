package me.blueslime.meteor.bukkit.worlds;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.api.scheduler.ExecutionTarget;
import java.util.Objects;
import java.util.UUID;

/**
 * Detached world identity plus exact chunk affinity. UUID fences replaced worlds with the same key.
 */
public record ChunkRef(
    NamespacedKey world,
    UUID worldId,
    int chunkX,
    int chunkZ
) {
    public ChunkRef {
        Objects.requireNonNull(world);
        Objects.requireNonNull(worldId);
        Math.addExact(Math.multiplyExact(chunkX, 16), 15);
        Math.addExact(Math.multiplyExact(chunkZ, 16), 15);
    }

    public ExecutionTarget.Region target() {
        return new ExecutionTarget.Region(world, chunkX, chunkZ);
    }

    public int x(int localX) {
        return block(chunkX, localX);
    }

    public int z(int localZ) {
        return block(chunkZ, localZ);
    }

    private static int block(int chunk, int local) {
        Objects.checkIndex(local, 16);
        return Math.addExact(Math.multiplyExact(chunk, 16), local);
    }
}
