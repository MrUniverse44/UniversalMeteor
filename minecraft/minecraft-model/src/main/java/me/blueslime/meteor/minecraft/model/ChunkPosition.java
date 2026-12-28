package me.blueslime.meteor.minecraft.model;

import java.util.Objects;

public record ChunkPosition(
    WorldId world,
    int x,
    int z
) {
    public ChunkPosition {
        Objects.requireNonNull(world);
    }

    public static ChunkPosition fromBlock(WorldId world, int x, int z) {
        return new ChunkPosition(world, Math.floorDiv(x, 16), Math.floorDiv(z, 16));
    }
}
