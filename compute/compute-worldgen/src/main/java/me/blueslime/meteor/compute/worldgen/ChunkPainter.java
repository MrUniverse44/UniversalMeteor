package me.blueslime.meteor.compute.worldgen;

import java.util.Objects;

/** Converts a detached plan into coalesced vertical ranges in the owning generator callback. */
public final class ChunkPainter {
    private ChunkPainter() {}

    public record Palette<B>(
        B bedrock,
        B stone,
        B soil,
        B surface,
        B oceanFloor,
        B water
    ) {
        public Palette {
            Objects.requireNonNull(bedrock);
            Objects.requireNonNull(stone);
            Objects.requireNonNull(soil);
            Objects.requireNonNull(surface);
            Objects.requireNonNull(oceanFloor);
            Objects.requireNonNull(water);
        }
    }

    public interface Sink<B> {
        WorldBounds bounds();

        /** All coordinates are chunk local except Y. End coordinates are exclusive. */
        void region(int x0, int y0, int z0, int x1, int y1, int z1, B block);

        default void block(int x, int y, int z, B block) {
            region(x, y, z, x + 1, y + 1, z + 1, block);
        }
    }

    public static <B> void paint(ChunkTerrain plan, Palette<B> palette, Sink<B> sink) {
        Objects.requireNonNull(plan);
        Objects.requireNonNull(palette);
        Objects.requireNonNull(sink);
        var bounds = plan.bounds();
        if (!bounds.equals(sink.bounds())) {
            throw new IllegalArgumentException("Chunk bounds do not match plan");
        }
        sink.region(0, bounds.minY(), 0, 16, bounds.minY() + 1, 16, palette.bedrock());
        for (int z = 0; z < ChunkTerrain.EDGE; z++) {
            for (int x = 0; x < ChunkTerrain.EDGE; x++) {
                var col = plan.column(x, z);
                fill(sink, x, z, col.stoneFrom(), col.stoneTo(), palette.stone());
                fill(sink, x, z, col.soilFrom(), col.soilTo(), palette.soil());
                sink.block(
                    x,
                    col.topY(),
                    z,
                    col.biome() == ChunkTerrain.BiomeBand.OCEAN
                        ? palette.oceanFloor()
                        : palette.surface()
                );
                fill(sink, x, z, col.waterFrom(), col.waterTo(), palette.water());
            }
        }
    }

    private static <B> void fill(Sink<B> sink, int x, int z, int from, int to, B block) {
        if (from < to) {
            sink.region(x, from, z, x + 1, to, z + 1, block);
        }
    }
}
