package me.blueslime.meteor.compute.worldgen;

import java.util.List;
import java.util.Objects;

/** Versioned deterministic, non-vanilla heightfield profile in block coordinates. */
public record WorldTerrainProfile(
    int baseHeight,
    List<Octave> octaves,
    int waterLevel,
    int soilDepth,
    int highlandHeight
) {
    public static final int VERSION = 1;

    public record Octave(
        int cellSize,
        int amplitude,
        long salt
    ) {
        public Octave {
            if (cellSize < 1
                || cellSize > 4096
                || Integer.bitCount(cellSize) != 1
                || amplitude < 1
                || amplitude > 2048) {
                throw new IllegalArgumentException("Invalid octave size or amplitude");
            }
        }
    }

    public WorldTerrainProfile {
        octaves = List.copyOf(octaves);
        if (octaves.isEmpty() || octaves.size() > 8 || soilDepth < 0 || soilDepth > 32) {
            throw new IllegalArgumentException("Invalid terrain profile");
        }
        int amplitude = octaves.stream().mapToInt(Octave::amplitude).sum();
        if (amplitude > 4096
            || (long) baseHeight - amplitude < -1_000_000
            || (long) baseHeight + amplitude > 1_000_000
            || highlandHeight < waterLevel) {
            throw new IllegalArgumentException("Invalid world height interval");
        }
    }

    public int minimumSurface() {
        return baseHeight - octaves.stream().mapToInt(Octave::amplitude).sum();
    }

    public int maximumSurface() {
        return baseHeight + octaves.stream().mapToInt(Octave::amplitude).sum();
    }

    public void verify(WorldBounds bounds) {
        Objects.requireNonNull(bounds);
        if (minimumSurface() <= bounds.minY()
            || maximumSurface() >= bounds.maxY()
            || waterLevel < bounds.minY()
            || waterLevel >= bounds.maxY()) {
            throw new IllegalArgumentException("Terrain profile exceeds generation world bounds");
        }
    }

    public static WorldTerrainProfile overworld() {
        return new WorldTerrainProfile(
            76,
            List.of(
                new Octave(128, 26, 0x9817L),
                new Octave(32, 9, 0x299aL),
                new Octave(8, 3, 0x1910L)
            ),
            62,
            3,
            100
        );
    }
}
