package me.blueslime.meteor.compute.worldgen;

import me.blueslime.meteor.compute.java.JavaTerrainComputer;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ChunkPainterTest {
    private final WorldBounds bounds = new WorldBounds(-64, 320);

    @Test
    void nativeIndependentPainterWritesBoundedNonOverlappingColumns() {
        var planner = new ChunkTerrainPlanner(
            new JavaTerrainComputer(),
            WorldTerrainProfile.overworld(),
            16
        );
        var plan = planner.plan(4621, -1, 2, bounds);
        var palette = new ChunkPainter.Palette<>("bedrock", "stone", "soil", "grass", "sand", "water");
        var blocks = new HashMap<Long, String>();
        var sink = new ChunkPainter.Sink<String>() {
            public WorldBounds bounds() {
                return bounds;
            }

            public void region(
                int x0,
                int y0,
                int z0,
                int x1,
                int y1,
                int z1,
                String block
            ) {
                assertTrue(
                    x0 >= 0
                        && z0 >= 0
                        && x1 <= 16
                        && z1 <= 16
                        && y0 >= bounds.minY()
                        && y1 <= bounds.maxY()
                );
                assertTrue(x0 < x1 && y0 < y1 && z0 < z1);
                for (int x = x0; x < x1; x++) {
                    for (int y = y0; y < y1; y++) {
                        for (int z = z0; z < z1; z++) {
                            assertNull(blocks.put(key(x, y, z), block), "Overlap");
                        }
                    }
                }
            }
        };
        ChunkPainter.paint(plan, palette, sink);
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                var col = plan.column(x, z);
                assertEquals("bedrock", blocks.get(key(x, bounds.minY(), z)));
                assertNotNull(blocks.get(key(x, col.topY(), z)));
                assertNull(blocks.get(key(x, col.firstAir(true), z)));
            }
        }
        assertThrows(
            IllegalArgumentException.class,
            () -> ChunkPainter.paint(
                plan,
                palette,
                new ChunkPainter.Sink<String>() {
                    public WorldBounds bounds() {
                        return new WorldBounds(0, 100);
                    }

                    public void region(
                        int x0,
                        int y0,
                        int z0,
                        int x1,
                        int y1,
                        int z1,
                        String b
                    ) {
                        fail("No writes on mismatch");
                    }
                }
            )
        );
    }

    private long key(int x, int y, int z) {
        return ((long) (y - bounds.minY()) << 8) | (z << 4) | x;
    }
}
