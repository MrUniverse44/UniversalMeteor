package me.blueslime.meteor.compute.worldgen;

/** Inclusive minimum, exclusive maximum. Bounds are part of a chunk cache identity. */
public record WorldBounds(
    int minY,
    int maxY
) {
    public WorldBounds {
        long size = (long) maxY - minY;
        if (minY < -1_000_000 || maxY > 1_000_001 || size < 2 || size > 4096) {
            throw new IllegalArgumentException("Invalid chunk vertical bounds");
        }
    }
}
