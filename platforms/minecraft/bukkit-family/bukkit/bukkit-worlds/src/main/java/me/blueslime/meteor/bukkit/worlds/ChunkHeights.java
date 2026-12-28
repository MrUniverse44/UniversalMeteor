package me.blueslime.meteor.bukkit.worlds;

import java.util.Objects;

/** Detached snapshot of the native MOTION_BLOCKING height map for one chunk. */
public final class ChunkHeights {
    private final ChunkRef chunk;
    private final int[] heights;

    public ChunkHeights(ChunkRef chunk, int[] heights) {
        this.chunk = Objects.requireNonNull(chunk);
        if (Objects.requireNonNull(heights).length != 256) {
            throw new IllegalArgumentException("Expected 16x16 chunk columns");
        }
        this.heights = heights.clone();
    }

    public ChunkRef chunk() {
        return chunk;
    }

    public int height(int localX, int localZ) {
        Objects.checkIndex(localX, 16);
        Objects.checkIndex(localZ, 16);
        return heights[localZ * 16 + localX];
    }

    public int[] heights() {
        return heights.clone();
    }
}
