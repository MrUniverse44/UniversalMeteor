package me.blueslime.meteor.bukkit.worldgen;

import me.blueslime.meteor.compute.worldgen.*;
import org.bukkit.HeightMap;
import org.bukkit.Material;
import org.bukkit.block.Biome;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;

import java.util.*;

/**
 * Explicit generator for NEW worlds. The native generation callback owns the ChunkData. Meteor
 * neither loads neighbouring chunks nor mutates a live world. Height plans can use a thread-safe
 * Java/FFM engine selected by the consumer. Vanilla caves, structures, decorations and mobs are
 * disabled by default. This is a deterministic heightfield generator, not vanilla parity.
 */
public final class BukkitTerrainGenerator extends ChunkGenerator {
    public record Palette(
        Material bedrock,
        Material stone,
        Material soil,
        Material surface,
        Material oceanFloor,
        Material water
    ) {
        public Palette {
            for (var material : List.of(bedrock, stone, soil, surface, oceanFloor, water)) {
                if (!material.isBlock() || material.isAir()) {
                    throw new IllegalArgumentException("Not a terrain block: " + material);
                }
            }
            for (var material : List.of(bedrock, stone, soil, surface, oceanFloor)) {
                if (!material.isSolid()) {
                    throw new IllegalArgumentException("Expected solid terrain block: " + material);
                }
            }
            if (water != Material.WATER && water != Material.LAVA) {
                throw new IllegalArgumentException("Sea material must be a fluid");
            }
        }

        public static Palette overworld() {
            return new Palette(
                Material.BEDROCK,
                Material.STONE,
                Material.DIRT,
                Material.GRASS_BLOCK,
                Material.SAND,
                Material.WATER
            );
        }
    }

    public record Biomes(
        Biome ocean,
        Biome land,
        Biome highland
    ) {
        public Biomes {
            Objects.requireNonNull(ocean);
            Objects.requireNonNull(land);
            Objects.requireNonNull(highland);
        }

        public List<Biome> all() {
            return List.copyOf(new LinkedHashSet<>(List.of(ocean, land, highland)));
        }
    }

    public record VanillaFeatures(
        boolean caves,
        boolean decorations,
        boolean structures,
        boolean mobs
    ) {
        public static VanillaFeatures none() {
            return new VanillaFeatures(false, false, false, false);
        }
    }

    private final ChunkTerrainPlanner planner;
    private final Palette palette;
    private final VanillaFeatures vanilla;
    private final BiomeProvider biomes;

    public BukkitTerrainGenerator(
        ChunkTerrainPlanner planner,
        Palette palette,
        VanillaFeatures vanilla,
        Optional<Biomes> biomes
    ) {
        this.planner = Objects.requireNonNull(planner);
        this.palette = Objects.requireNonNull(palette);
        this.vanilla = Objects.requireNonNull(vanilla);
        this.biomes = Objects.requireNonNull(biomes).map(BandProvider::new).orElse(null);
    }

    private static WorldBounds bounds(WorldInfo world) {
        return new WorldBounds(world.getMinHeight(), world.getMaxHeight());
    }

    @Override
    public void generateNoise(
        WorldInfo world,
        Random random,
        int chunkX,
        int chunkZ,
        ChunkData data
    ) {
        var bounds = bounds(world);
        var plan = planner.plan(world.getSeed(), chunkX, chunkZ, bounds);
        // Detached painter validates before mutation. The native callback is the
        // only owner of ChunkData, and no neighbouring chunk is fetched.
        // Bukkit explicitly permits the native buffer to have a different
        // Y range from WorldInfo. Clip writes to the buffer, not the world profile.
        var bufferBounds = new WorldBounds(data.getMinHeight(), data.getMaxHeight());
        ChunkPainter.paint(
            plan,
            new ChunkPainter.Palette<>(
                palette.bedrock(),
                palette.stone(),
                palette.soil(),
                palette.surface(),
                palette.oceanFloor(),
                palette.water()
            ),
            new ChunkPainter.Sink<Material>() {
                @Override
                public WorldBounds bounds() {
                    return bounds;
                }

                @Override
                public void region(
                    int x0,
                    int y0,
                    int z0,
                    int x1,
                    int y1,
                    int z1,
                    Material block
                ) {
                    int from = Math.max(y0, bufferBounds.minY()),
                        to = Math.min(y1, bufferBounds.maxY());
                    if (from < to) {
                        data.setRegion(x0, from, z0, x1, to, z1, block);
                    }
                }

                @Override
                public void block(int x, int y, int z, Material block) {
                    if (y >= bufferBounds.minY() && y < bufferBounds.maxY()) {
                        data.setBlock(x, y, z, block);
                    }
                }
            }
        );
    }

    @Override
    public int getBaseHeight(WorldInfo world, Random random, int x, int z, HeightMap kind) {
        boolean includeFluid = switch (Objects.requireNonNull(kind)) {
        case OCEAN_FLOOR, OCEAN_FLOOR_WG -> false;
        default -> true;
        };
        // Bukkit's callback contract is the highest block Y, not first free Y.
        return planner.column(world.getSeed(), x, z, bounds(world)).firstAir(includeFluid) - 1;
    }

    @Override
    public BiomeProvider getDefaultBiomeProvider(WorldInfo world) {
        return biomes;
    }

    @Override
    public boolean isParallelCapable() {
        return true;
    }

    @Override
    public boolean shouldGenerateNoise() {
        return false;
    }

    @Override
    public boolean shouldGenerateSurface() {
        return false;
    }

    @Override
    public boolean shouldGenerateBedrock() {
        return false;
    }

    @Override
    public boolean shouldGenerateCaves() {
        return vanilla.caves();
    }

    @Override
    public boolean shouldGenerateDecorations() {
        return vanilla.decorations();
    }

    @Override
    public boolean shouldGenerateStructures() {
        return vanilla.structures();
    }

    @Override
    public boolean shouldGenerateMobs() {
        return vanilla.mobs();
    }

    private final class BandProvider extends BiomeProvider {
        private final Biomes palette;
        private final List<Biome> all;

        private BandProvider(Biomes palette) {
            this.palette = palette;
            this.all = palette.all();
        }

        @Override
        public Biome getBiome(WorldInfo world, int x, int y, int z) {
            return switch (planner.column(world.getSeed(), x, z, bounds(world)).biome()) {
            case OCEAN -> palette.ocean();
            case LAND -> palette.land();
            case HIGHLAND -> palette.highland();
            };
        }

        @Override
        public List<Biome> getBiomes(WorldInfo world) {
            return all;
        }
    }
}
