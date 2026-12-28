package me.blueslime.meteor.minecraft.model;

import java.util.Objects;

public record BlockPosition(
    WorldId world,
    int x,
    int y,
    int z
) {
    public BlockPosition {
        Objects.requireNonNull(world);
    }

    public ChunkPosition chunk() {
        return ChunkPosition.fromBlock(world, x, z);
    }
}
