package me.blueslime.meteor.compute.worldgen;

import java.util.Objects;

/** Compact immutable 16x16 chunk, independent of native world or block handles. */
public final class ChunkTerrain {
    public static final int EDGE = 16;

    public enum BiomeBand {
        OCEAN,
        LAND,
        HIGHLAND
    }

    public record Column(
        int bedrockY,
        int stoneFrom,
        int stoneTo,
        int soilFrom,
        int soilTo,
        int topY,
        int waterFrom,
        int waterTo,
        BiomeBand biome
    ) {
        public int firstAir(boolean includeWater) {
            return includeWater ? Math.max(topY + 1, waterTo) : topY + 1;
        }
    }

    private final WorldBounds bounds;
    private final WorldTerrainProfile profile;
    private final int[] surfaces;

    ChunkTerrain(WorldBounds bounds, WorldTerrainProfile profile, int[] surfaces) {
        this.bounds = Objects.requireNonNull(bounds);
        this.profile = Objects.requireNonNull(profile);
        if (surfaces.length != EDGE * EDGE) {
            throw new IllegalArgumentException("Chunk surface count");
        }
        this.surfaces = surfaces.clone();
        for (int height : this.surfaces) {
            if (height <= bounds.minY() || height >= bounds.maxY()) {
                throw new IllegalArgumentException("Surface outside chunk");
            }
        }
    }

    public int surface(int x, int z) {
        Objects.checkIndex(x, EDGE);
        Objects.checkIndex(z, EDGE);
        return surfaces[z * EDGE + x];
    }

    public Column column(int x, int z) {
        int top = surface(x, z), min = bounds.minY();
        int soil = Math.max(min + 1, top - profile.soilDepth());
        int waterStart = top + 1, waterEnd = Math.max(waterStart, profile.waterLevel() + 1);
        var biome = top < profile.waterLevel()
            ? BiomeBand.OCEAN
            : top >= profile.highlandHeight() ? BiomeBand.HIGHLAND : BiomeBand.LAND;
        return new Column(min, min + 1, soil, soil, top, top, waterStart, waterEnd, biome);
    }

    public WorldBounds bounds() {
        return bounds;
    }

    public int[] surfaces() {
        return surfaces.clone();
    }
}
